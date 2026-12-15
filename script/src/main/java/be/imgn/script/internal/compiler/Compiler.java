package be.imgn.script.internal.compiler;

import be.imgn.script.Source;
import be.imgn.script.internal.codegen.ModuleClassEmitter;
import be.imgn.script.internal.codegen.ModuleClassEmitter.EmittedModule;
import be.imgn.script.internal.codegen.ModuleSizeCheck;
import be.imgn.script.internal.codegen.SnippetClassEmitter;
import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.java.StructRecords;
import be.imgn.script.internal.layout.LayoutDescription;
import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.lowering.HostBridges;
import be.imgn.script.internal.lowering.Lowerer;
import be.imgn.script.internal.runtime.ScriptStacks;
import be.imgn.script.internal.semantics.BoundModule;
import be.imgn.script.internal.semantics.Checker;
import be.imgn.script.internal.semantics.CompilingModule;
import be.imgn.script.internal.semantics.ExpectedResult;
import be.imgn.script.internal.semantics.FunctionSymbol;
import be.imgn.script.internal.semantics.LocalVariable;
import be.imgn.script.internal.semantics.ModulePublications;
import be.imgn.script.internal.syntax.Lexer;
import be.imgn.script.internal.syntax.Parser;
import be.imgn.script.internal.syntax.SourceSpan;
import be.imgn.script.internal.syntax.SourceText;
import be.imgn.script.internal.vm.DefinitionFingerprint;
import be.imgn.script.internal.vm.Dependency;
import be.imgn.script.internal.vm.GlobalScope;
import be.imgn.script.internal.vm.ModuleInterface;
import be.imgn.script.internal.vm.ModuleStateSchema;
import be.imgn.script.internal.vm.Publication;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/// Runs the compiler stages on one module or snippet: lexer, parser, checker and, when there is no error, lowering
/// and code generation.
///
/// The checker runs even after syntax errors (on the statements that parsed), so that one run reports as many
/// problems as possible.
public final class Compiler {

    private Compiler() {}

    /// Compiles `source` as the module `moduleName`, resolving global names against `globals`, with the production
    /// settings, as [#compile(Source, String, GlobalScope, CompilerSettings)] does.
    public static CompilationResult compile(Source source, String moduleName, GlobalScope globals) {
        return compile(source, moduleName, globals, CompilerSettings.PRODUCTION);
    }

    /// Compiles `source` as the module `moduleName` with the settings `settings`, resolving global names against
    /// `globals`: a VM's live definitions on its own thread, or a snapshot of them on any thread (design 7).
    public static CompilationResult compile(
            Source source, String moduleName, GlobalScope globals, CompilerSettings settings) {
        // The types of other modules are named with their module in every diagnostic (milestone 6 design 6.2).
        return CompilingModule.compile(moduleName, () -> compileModule(source, moduleName, globals, settings));
    }

    private static CompilationResult compileModule(
            Source source, String moduleName, GlobalScope globals, CompilerSettings settings) {
        var sourceText = new SourceText(source.name(), source.text());
        var diagnostics = new DiagnosticBag(sourceText);
        var tokens = Lexer.tokenize(sourceText, diagnostics);
        var syntax = Parser.parse(sourceText, tokens, diagnostics);
        var boundModule = Checker.check(syntax, moduleName, globals, diagnostics, settings.aliasWriteCheck());
        if (diagnostics.hasErrors()) {
            return CompilationResult.failed(moduleName, source.name(), diagnostics.diagnostics());
        }
        var structRecords = globals.javaClasses().structRecords();
        var loweredModule = Lowerer.lower(boundModule, structRecords, settings);
        if (!ModuleSizeCheck.check(loweredModule, globals.javaClasses(), settings.metered(), diagnostics)) {
            return CompilationResult.failed(moduleName, source.name(), diagnostics.diagnostics());
        }
        var layouts = layoutsOf(boundModule);
        var stateSchema = StateSchemas.of(moduleName, boundModule, syntax, loweredModule, layouts);
        return generate(
                moduleName,
                source.name(),
                diagnostics,
                () -> ModuleClassEmitter.emit(loweredModule, globals.javaClasses(), settings.metered()),
                new UnitFacts(
                        boundModule.dependencies(),
                        exportedFunctionsOf(boundModule, structRecords),
                        layouts,
                        interfaceOf(moduleName, boundModule),
                        boundModule.imports(),
                        boundModule.interfaceUses(),
                        publicationsOf(boundModule.publications()),
                        boundModule.publications().uses(),
                        stateSchema,
                        globals),
                0);
    }

    /// Compiles `source` as a snippet that must produce `expected`, with the production settings, as
    /// [#compileSnippet(Source, ExpectedResult, GlobalScope, CompilerSettings)] does.
    public static CompilationResult compileSnippet(Source source, ExpectedResult expected, GlobalScope globals) {
        return compileSnippet(source, expected, globals, CompilerSettings.PRODUCTION);
    }

    /// Compiles `source` as a snippet (milestone 2 design 6) that must produce `expected`, with the settings
    /// `settings`, resolving global names against `globals`, as
    /// [#compile(Source, String, GlobalScope, CompilerSettings)] does. The result's unit is named
    /// [ScriptStacks#SNIPPET_NAME], and its one class is [SnippetClassEmitter#CLASS_NAME].
    public static CompilationResult compileSnippet(
            Source source, ExpectedResult expected, GlobalScope globals, CompilerSettings settings) {
        var unitName = ScriptStacks.SNIPPET_NAME;
        var sourceText = new SourceText(source.name(), source.text());
        var diagnostics = new DiagnosticBag(sourceText);
        var tokens = Lexer.tokenize(sourceText, diagnostics);
        var syntax = Parser.parseSnippet(sourceText, tokens, diagnostics);
        var boundSnippet = Checker.checkSnippet(syntax, expected, globals, diagnostics, settings.aliasWriteCheck());
        if (diagnostics.hasErrors()) {
            return CompilationResult.failed(unitName, source.name(), diagnostics.diagnostics());
        }
        var loweredSnippet = Lowerer.lower(boundSnippet, settings);
        if (!ModuleSizeCheck.check(loweredSnippet, globals.javaClasses(), settings.metered(), diagnostics)) {
            return CompilationResult.failed(unitName, source.name(), diagnostics.diagnostics());
        }
        return generate(
                unitName,
                source.name(),
                diagnostics,
                () -> SnippetClassEmitter.emit(loweredSnippet, globals.javaClasses(), settings.metered()),
                new UnitFacts(
                        boundSnippet.dependencies(),
                        List.of(),
                        List.of(),
                        null,
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        null,
                        globals),
                syntax.body().span().start());
    }

    /// Returns the exported functions of `module`, in source order, compiled for an engine whose struct records are
    /// `structRecords`.
    private static List<ExportedFunction> exportedFunctionsOf(BoundModule module, StructRecords structRecords) {
        return module.functions().stream()
                .filter(function -> function.symbol().exported())
                .map(function -> new ExportedFunction(
                        function.symbol().name(),
                        function.parameters().stream().map(LocalVariable::name).toList(),
                        function.symbol().parameterTypes(),
                        function.symbol().returnType(),
                        HostBridges.typeWithoutRecord(function.symbol(), structRecords)))
                .toList();
    }

    /// Returns the interface of `module`, the module `moduleName` checked: its exports with their fingerprints,
    /// and the fingerprints of its publications (milestone 6 design 6.5, 7.2).
    private static ModuleInterface interfaceOf(String moduleName, BoundModule module) {
        return ModuleInterface.of(
                moduleName,
                module.exports(),
                InterfaceFingerprints.of(moduleName, module.exports()),
                InterfaceFingerprints.ofPublications(
                        moduleName, module.publications().published()),
                module.imports().stream().map(ModuleInterface::moduleName).toList());
    }

    /// Returns what installation needs of the publications of a module (milestone 6 design 7.2, 7.3): each
    /// path, in source order, with a function's method type and the signature of the function it replaces.
    private static List<Publication> publicationsOf(ModulePublications publications) {
        var result = new ArrayList<Publication>();
        for (var symbol : publications.published()) {
            var path = symbol.name();
            var descriptor =
                    symbol instanceof FunctionSymbol function ? ModuleClassEmitter.methodTypeOf(function) : null;
            result.add(new Publication(path, descriptor, publications.replaced().get(path)));
        }
        return result;
    }

    /// Returns the layouts of the types `module` declares, in declaration order.
    private static List<LayoutDescription> layoutsOf(BoundModule module) {
        var layouts = new Layouts();
        var descriptions = new ArrayList<LayoutDescription>();
        for (var type : module.types()) {
            descriptions.add(LayoutDescription.of(type, layouts));
        }
        return descriptions;
    }

    /// Generates the class of a checked unit with `emitter`, and its result with `facts`. A class that exceeds a JVM
    /// limit gets a diagnostic at
    /// `limitOffset`.
    private static CompilationResult generate(
            String unitName,
            String sourceName,
            DiagnosticBag diagnostics,
            Supplier<EmittedModule> emitter,
            UnitFacts facts,
            int limitOffset) {
        try {
            var emitted = emitter.get();
            return new CompilationResult(
                    unitName,
                    sourceName,
                    diagnostics.diagnostics(),
                    List.of(emitted.moduleClass()),
                    emitted.linkage(),
                    facts.dependencies(),
                    facts.exportedFunctions(),
                    facts.layouts(),
                    emitted.valueCallTypes(),
                    facts.moduleInterface(),
                    linkedModules(unitName, facts.imports(), emitted.linkage()),
                    interfaceUses(facts.interfaceUses(), emitted.linkage(), facts.globals()),
                    facts.publications(),
                    facts.publicationUses(),
                    facts.stateSchema());
        } catch (IllegalArgumentException classFileLimitExceeded) {
            // A safety net behind ModuleSizeCheck: the Class-File API rejects a class that exceeds a JVM limit with
            // this exception, and a script must get a diagnostic, never a JVM error.
            var reason = "the class file exceeds a JVM limit (" + classFileLimitExceeded.getMessage() + ")";
            diagnostics.report(DiagnosticCode.MODULE_TOO_LARGE, SourceSpan.emptyAt(limitOffset), reason);
            return CompilationResult.failed(unitName, sourceName, diagnostics.diagnostics());
        }
    }

    /// Returns the names of the modules a unit links, as [CompilationResult#linkedModules()] lists them: those
    /// of `imports`, the modules it imports, then each other module one of `linkage` names.
    private static List<String> linkedModules(
            String unitName, List<ModuleInterface> imports, List<LinkageRequest> linkage) {
        var modules = new LinkedHashSet<String>();
        for (var imported : imports) {
            modules.add(imported.moduleName());
        }
        for (var request : linkage) {
            var module = switch (request) {
                case LinkageRequest.ImportedFunction function -> function.module();
                case LinkageRequest.ImportedVariable variable -> variable.module();
                case LinkageRequest.FunctionConstant function -> function.module();
                case LinkageRequest.LambdaConstant lambda -> lambda.identity().module();
                default -> null;
            };
            if (module != null && !module.equals(unitName)) {
                modules.add(module);
            }
        }
        return List.copyOf(modules);
    }

    /// Returns the fingerprints of the definitions of other modules a unit uses, as
    /// [CompilationResult#interfaceUses()] lists them: `namedUses`, the exports it names, then those that
    /// `linkage` reaches without a name, each once: the methods and operators it calls. A variable it links is
    /// always named. A function a folded constant holds needs no use of its own: the constant's fingerprint
    /// names it by its identity and its type, which the exporting module, compiled against the same
    /// definitions, resolved.
    private static List<DefinitionFingerprint> interfaceUses(
            List<DefinitionFingerprint> namedUses, List<LinkageRequest> linkage, GlobalScope globals) {
        var uses = new LinkedHashMap<String, DefinitionFingerprint>();
        for (var use : namedUses) {
            uses.putIfAbsent(use.module() + "." + use.key(), use);
        }
        for (var request : linkage) {
            if (request instanceof LinkageRequest.ImportedFunction function) {
                var use = fingerprintIn(globals, function.module(), function.methodName());
                uses.putIfAbsent(use.module() + "." + use.key(), use);
            }
        }
        return List.copyOf(uses.values());
    }

    /// Returns the fingerprint of the definition `key` of the module `module`, whose interface `globals` holds,
    /// since the unit was compiled against it.
    private static DefinitionFingerprint fingerprintIn(GlobalScope globals, String module, String key) {
        var moduleInterface = globals.moduleInterface(module);
        var fingerprint = moduleInterface == null ? null : moduleInterface.fingerprint(key);
        if (fingerprint == null) {
            throw new IllegalStateException(
                    "the unit links '" + module + "." + key + "', which its definitions do not export");
        }
        return fingerprint;
    }

    /// What a compilation result records about a checked unit besides its classes: the global definitions it
    /// uses; for a module, its exported functions, the layouts of its types, its interface, the interfaces of
    /// the modules it imports, the fingerprints of the exports of other modules it names and its state schema;
    /// and the definitions it was compiled against.
    private record UnitFacts(
            List<Dependency> dependencies,
            List<ExportedFunction> exportedFunctions,
            List<LayoutDescription> layouts,
            @Nullable ModuleInterface moduleInterface,
            List<ModuleInterface> imports,
            List<DefinitionFingerprint> interfaceUses,
            List<Publication> publications,
            List<DefinitionFingerprint> publicationUses,
            @Nullable ModuleStateSchema stateSchema,
            GlobalScope globals) {}
}
