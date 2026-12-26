package be.imgn.script.internal.compiler;

import be.imgn.script.Source;
import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.syntax.FunctionDeclaration;
import be.imgn.script.internal.syntax.ImportDeclaration;
import be.imgn.script.internal.syntax.ModuleSyntax;
import be.imgn.script.internal.syntax.SourceSpan;
import be.imgn.script.internal.syntax.SourceText;
import be.imgn.script.internal.syntax.Statement;
import be.imgn.script.internal.syntax.TypeDeclaration;
import be.imgn.script.internal.vm.GlobalScope;
import be.imgn.script.internal.vm.ModuleInterface;
import be.imgn.script.internal.vm.ReloadScope;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// Compiles several modules together (milestone 6 design 6.4): it orders the sources so that each comes after
/// the sources of the batch it imports, among those free to come next the one whose module name sorts first
/// ([ModuleNames#ORDER]), whatever the order the host listed them in, and compiles them in that order, each
/// against the definitions plus the interfaces of the sources compiled before it and the publications of those
/// it imports, directly or not (design 7.2): a path another source publishes is E0310 in a source not ordered
/// after it.
///
/// A cycle among the sources is E0304 on each import that is part of it, naming the cycle, and then nothing is
/// compiled: a cycle has no load order. A source that imports a source with errors, directly or not, is not
/// compiled, since the interface it would import may be wrong; every other source is, so that one batch reports
/// as many errors as it can.
public final class BatchCompiler {

    /// Marks a source a walk of the imports has not reached.
    private static final int NOT_REACHED = -1;

    private final List<BatchSource> sources;

    /// Each source lexed and parsed, once: for its imports and publications, then to compile it.
    private final List<ParsedModule> parsed = new ArrayList<>();

    private final List<List<Import>> imports = new ArrayList<>();

    /// The modules of the batch that publish each path, in the order of their module names, by path. Only looked up.
    private final Map<String, List<String>> publishers = new HashMap<>();

    /// The index of each source, by module name. Only looked up.
    private final Map<String, Integer> indexes = new LinkedHashMap<>();

    private BatchCompiler(List<BatchSource> sources) {
        this.sources = sources;
        for (var index = 0; index < sources.size(); index++) {
            indexes.put(sources.get(index).moduleName(), index);
        }
        for (var source : sources) {
            var parsedSource = ParsedModule.parse(source.source());
            parsed.add(parsedSource);
            var syntax = parsedSource.syntax();
            imports.add(importsOf(syntax));
            for (var path : publishedNames(syntax)) {
                publishers.computeIfAbsent(path, _ -> new ArrayList<>()).add(source.moduleName());
            }
        }
    }

    /// Compiles `sources` against `globals` with `settings`, and returns the result of each source compiled, in
    /// the order they were compiled: when one has errors, the batch failed, and the results carry the
    /// diagnostics of every source compiled, in dependency order. After a cycle, they are those of the sources
    /// whose imports are part of it, holding only E0304, in the order of their module names.
    ///
    /// @throws IllegalArgumentException if two sources are of the same module, or a source's module is
    ///     installed in `globals`
    public static List<ModuleCompilation> compileAll(
            List<BatchSource> sources, GlobalScope globals, CompilerSettings settings) {
        requireDistinctNewModules(sources, globals);
        var batch = new BatchCompiler(byModuleName(sources));
        var order = batch.dependencyOrder();
        if (order.size() < sources.size()) {
            return batch.notCompiled(batch.cycleResults(), globals, settings);
        }
        return batch.compileInOrder(order, globals, settings);
    }

    /// Compiles `sources` for a reload against `globals` with `settings` (milestone 7 design HR1): as
    /// [#compileAll(List, GlobalScope, CompilerSettings)] does, except that a source of a module installed in
    /// `globals` is a replacement, and the batch compiles without the interfaces and publications of the modules
    /// it replaces. A replacement that imports, directly or not, an installed module outside the batch that
    /// imports it is a cycle (E0304), and then nothing is compiled.
    ///
    /// @throws IllegalArgumentException if two sources are of the same module
    public static List<ModuleCompilation> compileReload(
            List<BatchSource> sources, GlobalScope globals, CompilerSettings settings) {
        var names = new HashSet<String>();
        var replaced = new HashSet<String>();
        for (var source : sources) {
            var name = source.moduleName();
            if (!names.add(name)) {
                throw new IllegalArgumentException("two sources of the batch are of module '" + name + "'");
            }
            if (globals.moduleInterface(name) != null) {
                replaced.add(name);
            }
        }
        var batch = new BatchCompiler(byModuleName(sources));
        var order = batch.dependencyOrder();
        if (order.size() < sources.size()) {
            return batch.notCompiled(batch.cycleResults(), globals, settings);
        }
        var cycles = batch.installedCycleResults(globals, replaced);
        if (!cycles.isEmpty()) {
            return batch.notCompiled(cycles, globals, settings);
        }
        return batch.compileInOrder(order, new ReloadScope(globals, replaced), settings);
    }

    /// Returns the results of the replacements with an import that leads, directly or not, to an installed
    /// module outside the batch that imports the replacement, each carrying E0304 on each such import, in the
    /// order of module names; empty if there is none.
    private List<CompilationResult> installedCycleResults(GlobalScope globals, Set<String> replaced) {
        var results = new ArrayList<CompilationResult>();
        for (var index = 0; index < sources.size(); index++) {
            var moduleName = sources.get(index).moduleName();
            if (!replaced.contains(moduleName)) {
                continue;
            }
            var source = sources.get(index).source();
            var diagnostics = new DiagnosticBag(new SourceText(source.name(), source.text()));
            for (var anImport : imports.get(index)) {
                var path = installedCycle(moduleName, anImport.moduleName(), globals);
                if (!path.isEmpty()) {
                    diagnostics.report(DiagnosticCode.IMPORT_CYCLE, anImport.span(), cycleMessageOf(path));
                }
            }
            if (diagnostics.hasErrors()) {
                results.add(CompilationResult.failed(moduleName, source.name(), diagnostics.diagnostics()));
            }
        }
        return results;
    }

    /// Returns the shortest chain of imports from the replacement `replacement` through `first`, its import, to
    /// an installed module outside the batch that imports `replacement`, both ends included; empty if there is
    /// none. A module of the batch imports what its source imports, an installed one what its interface says.
    private List<String> installedCycle(String replacement, String first, GlobalScope globals) {
        // The module each reached module was first reached from. Looked up only.
        var previous = new HashMap<String, String>();
        previous.put(first, replacement);
        var pending = new ArrayList<>(List.of(first));
        for (var next = 0; next < pending.size(); next++) {
            var current = pending.get(next);
            var installed = indexes.containsKey(current) ? null : globals.moduleInterface(current);
            if (installed != null && installed.imports().contains(replacement)) {
                var path = new ArrayList<String>();
                for (var step = current; !step.equals(replacement); step = previous.getOrDefault(step, replacement)) {
                    path.addFirst(step);
                }
                path.addFirst(replacement);
                return List.copyOf(path);
            }
            for (var target : importedNames(current, installed)) {
                if (!target.equals(replacement) && !previous.containsKey(target)) {
                    previous.put(target, current);
                    pending.add(target);
                }
            }
        }
        return List.of();
    }

    private List<String> importedNames(String moduleName, @Nullable ModuleInterface installed) {
        var index = indexes.get(moduleName);
        if (index == null) {
            return installed == null ? List.of() : installed.imports();
        }
        var names = new ArrayList<String>();
        imports.get(index).forEach(anImport -> names.add(anImport.moduleName()));
        return names;
    }

    /// Returns `sources` sorted by module name ([ModuleNames#ORDER]), so that the order of a batch, its cycle
    /// messages and the order of its diagnostics never depend on the order the host listed them in.
    private static List<BatchSource> byModuleName(List<BatchSource> sources) {
        var sorted = new ArrayList<>(sources);
        sorted.sort(Comparator.comparing(BatchSource::moduleName, ModuleNames.ORDER));
        return List.copyOf(sorted);
    }

    private static void requireDistinctNewModules(List<BatchSource> sources, GlobalScope globals) {
        var names = new HashSet<String>();
        for (var source : sources) {
            var name = source.moduleName();
            if (!names.add(name)) {
                throw new IllegalArgumentException("two sources of the batch are of module '" + name + "'");
            }
            if (globals.moduleInterface(name) != null) {
                throw new IllegalArgumentException("module '" + name + "' of the batch is already installed");
            }
        }
    }

    /// Returns the names `syntax` publishes into the global scope with `export global` (milestone 6 design 7.2),
    /// each the path it publishes, in source order.
    private static List<String> publishedNames(ModuleSyntax syntax) {
        var names = new ArrayList<String>();
        for (var item : syntax.items()) {
            var name = switch (item) {
                case FunctionDeclaration function when function.published() -> function.name();
                case TypeDeclaration type when type.published() -> type.name();
                case Statement.ConstantDeclaration constant when constant.published() -> constant.name();
                case Statement.VariableDeclaration variable when variable.published() -> variable.name();
                default -> null;
            };
            if (name != null) {
                names.add(name);
            }
        }
        return names;
    }

    /// Returns the imports of `syntax`, a module's, at its top level, where they bind names, in source order.
    private static List<Import> importsOf(ModuleSyntax syntax) {
        var found = new ArrayList<Import>();
        for (var item : syntax.items()) {
            if (item instanceof ImportDeclaration declaration) {
                found.add(new Import(declaration.moduleName(), declaration.moduleSpan()));
            }
        }
        return found;
    }

    /// Returns the indexes of the sources in dependency order: each after the sources of the batch it imports,
    /// the one whose module name sorts first among those free to come next. Sources in a cycle, or after one, are
    /// left out.
    private List<Integer> dependencyOrder() {
        var order = new ArrayList<Integer>();
        var placed = new HashSet<Integer>();
        var progress = true;
        while (progress) {
            progress = false;
            for (var index = 0; index < sources.size() && !progress; index++) {
                if (!placed.contains(index) && placed.containsAll(batchImportsOf(index))) {
                    order.add(index);
                    placed.add(index);
                    progress = true;
                }
            }
        }
        return order;
    }

    /// Returns the indexes of the other sources of the batch the source `index` imports, in the order of its
    /// imports. A source that imports itself is left to its compilation, which reports it (E0304).
    private List<Integer> batchImportsOf(int index) {
        var imported = new ArrayList<Integer>();
        for (var anImport : imports.get(index)) {
            var target = indexes.get(anImport.moduleName());
            if (target != null && target != index && !imported.contains(target)) {
                imported.add(target);
            }
        }
        return imported;
    }

    /// Compiles the sources in `order`, each against `globals` and the interfaces of the sources compiled before
    /// it, in a scope of its own that does not change afterwards, so that its analysis checks it against the same.
    private List<ModuleCompilation> compileInOrder(
            List<Integer> order, GlobalScope globals, CompilerSettings settings) {
        var compiled = new LinkedHashMap<String, ModuleInterface>();
        var failed = new HashSet<Integer>();
        var results = new ArrayList<ModuleCompilation>();
        for (var index : order) {
            if (batchImportsOf(index).stream().anyMatch(failed::contains)) {
                failed.add(index);
                continue;
            }
            var source = sources.get(index);
            var scope = new BatchScope(globals, publishers, compiled, source.moduleName(), orderedAfter(index));
            var compilation =
                    Compiler.compile(source.source(), parsed.get(index), source.moduleName(), scope, settings);
            results.add(compilation);
            var compiledInterface = compilation.result().moduleInterface();
            if (compiledInterface == null) {
                failed.add(index);
            } else {
                compiled.put(compiledInterface.moduleName(), compiledInterface);
            }
        }
        return results;
    }

    /// Returns `results`, those of sources that were not compiled, as compilations without an analysis.
    private List<ModuleCompilation> notCompiled(
            List<CompilationResult> results, GlobalScope globals, CompilerSettings settings) {
        var compilations = new ArrayList<ModuleCompilation>();
        for (var result : results) {
            var source = sources.stream()
                    .filter(batchSource -> batchSource.moduleName().equals(result.moduleName()))
                    .findFirst()
                    .orElseThrow();
            compilations.add(
                    new ModuleCompilation(result, source.source(), source.moduleName(), null, globals, settings));
        }
        return compilations;
    }

    /// Returns the names of the modules of the batch the source `index` is ordered after: those it imports,
    /// directly or not.
    private Set<String> orderedAfter(int index) {
        var reached = new HashSet<String>();
        var pending = new ArrayList<>(batchImportsOf(index));
        while (!pending.isEmpty()) {
            int next = pending.removeLast();
            if (reached.add(sources.get(next).moduleName())) {
                pending.addAll(batchImportsOf(next));
            }
        }
        return reached;
    }

    /// Returns the results of the sources with an import that is part of a cycle, each carrying E0304 on each
    /// such import, in the order of their module names.
    private List<CompilationResult> cycleResults() {
        var results = new ArrayList<CompilationResult>();
        for (var index = 0; index < sources.size(); index++) {
            var source = sources.get(index).source();
            var diagnostics = new DiagnosticBag(new SourceText(source.name(), source.text()));
            for (var anImport : imports.get(index)) {
                var target = indexes.get(anImport.moduleName());
                if (target == null || target == index) {
                    continue;
                }
                var path = pathBetween(target, index);
                if (!path.isEmpty()) {
                    diagnostics.report(DiagnosticCode.IMPORT_CYCLE, anImport.span(), cycleMessage(path));
                }
            }
            if (diagnostics.hasErrors()) {
                var moduleName = sources.get(index).moduleName();
                results.add(CompilationResult.failed(moduleName, source.name(), diagnostics.diagnostics()));
            }
        }
        return results;
    }

    /// Returns the shortest chain of imports from the source `from` to the source `to`, both included, the
    /// earliest import first among those of the same length; empty if `from` does not reach `to`.
    private List<Integer> pathBetween(int from, int to) {
        // The source each reached source was first reached from; NOT_REACHED for the others.
        var previous = new int[sources.size()];
        Arrays.fill(previous, NOT_REACHED);
        previous[from] = from;
        var pending = new ArrayList<Integer>(List.of(from));
        for (var next = 0; next < pending.size() && previous[to] == NOT_REACHED; next++) {
            int current = pending.get(next);
            for (int target : batchImportsOf(current)) {
                if (previous[target] == NOT_REACHED) {
                    previous[target] = current;
                    pending.add(target);
                }
            }
        }
        var path = new ArrayList<Integer>();
        if (previous[to] == NOT_REACHED) {
            return path;
        }
        for (var step = to; step != from; step = previous[step]) {
            path.addFirst(step);
        }
        path.addFirst(from);
        return path;
    }

    /// Returns the message of E0304 for the cycle `path`, the modules in import order, each importing the next
    /// and the last the first: `modules 'a' and 'b' import each other: a imports b, b imports a; move what both
    /// need into another module`. The cycle is written from the module whose name sorts first, so that every
    /// import of one cycle reports the same message.
    private String cycleMessage(List<Integer> path) {
        var start = path.indexOf(path.stream().min(Integer::compare).orElseThrow());
        var names = new ArrayList<String>();
        for (var offset = 0; offset < path.size(); offset++) {
            names.add(sources.get(path.get((start + offset) % path.size())).moduleName());
        }
        return cycleMessageOf(names);
    }

    /// Returns the message of E0304 for the cycle `names`, the modules in import order, each importing the next
    /// and the last the first.
    private static String cycleMessageOf(List<String> names) {
        var chain = new ArrayList<String>();
        for (var offset = 0; offset < names.size(); offset++) {
            chain.add(names.get(offset) + " imports " + names.get((offset + 1) % names.size()));
        }
        return "modules " + quotedList(names) + " import each other: " + String.join(", ", chain)
                + "; move what both need into another module";
    }

    /// Returns `'a'`, `'a' and 'b'`, or `'a', 'b' and 'c'`.
    static String quotedList(List<String> names) {
        var quoted = new ArrayList<String>();
        for (var name : names) {
            quoted.add("'" + name + "'");
        }
        var last = quoted.removeLast();
        return quoted.isEmpty() ? last : String.join(", ", quoted) + " and " + last;
    }

    /// A source of a batch, and the name of its module.
    ///
    /// @param source the module's source
    /// @param moduleName the module's name
    public record BatchSource(Source source, String moduleName) {}

    /// An import of a source: the module it names, and where.
    private record Import(String moduleName, SourceSpan span) {}
}
