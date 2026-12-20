package be.imgn.script.internal.compiler;

import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.syntax.FunctionDeclaration;
import be.imgn.script.internal.syntax.ImportDeclaration;
import be.imgn.script.internal.syntax.Statement.ConstantDeclaration;
import be.imgn.script.internal.syntax.Statement.VariableDeclaration;
import be.imgn.script.internal.syntax.Token;
import be.imgn.script.internal.syntax.TopLevelItem;
import be.imgn.script.internal.syntax.TypeDeclaration;
import be.imgn.script.internal.vm.GlobalScope;
import be.imgn.script.internal.vm.RestrictedScope;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.SequencedSet;
import org.jspecify.annotations.Nullable;

/// What an engine forbids its modules to declare and import (design 5.8): module state (E0316, E0317), `global`
/// declarations (E0318) and imports outside an import rule (E0319). Each is a check of the syntax tree alone, so it
/// holds on every path that compiles a module, and reports nothing the checker would. The declaration rules say
/// which modules see a definition of the engine ([#scopeOf(String, GlobalScope)]).
///
/// An import rule's prefix and its importable prefixes are module names, written without a final `.`: a prefix
/// covers the module of that name and every module whose name continues it with `.` and more segments. A module
/// follows the rule of the longest prefix that covers it, alone; a module that no prefix covers imports freely.
///
/// @param moduleState whether a module may declare a top-level `var` or `coroutine fn`
/// @param globalDeclarations whether a module may declare with `export global`
/// @param importRules the module-name prefixes the modules covered by each prefix may import, by prefix
/// @param declarationRules the module-name prefixes of the modules that see the global definition at each path and
///     the definitions under it, by path
public record ModuleRules(
        boolean moduleState,
        boolean globalDeclarations,
        Map<String, SequencedSet<String>> importRules,
        Map<String, SequencedSet<String>> declarationRules) {

    /// The rules of an engine that forbids nothing.
    public static final ModuleRules NONE = new ModuleRules(true, true, Map.of(), Map.of());

    public ModuleRules {
        importRules = copyOf(importRules);
        declarationRules = copyOf(declarationRules);
    }

    private static Map<String, SequencedSet<String>> copyOf(Map<String, SequencedSet<String>> rules) {
        var copy = new LinkedHashMap<String, SequencedSet<String>>();
        rules.forEach((key, prefixes) -> copy.put(key, new LinkedHashSet<>(prefixes)));
        return copy;
    }

    /// Returns these rules with module state allowed or not as `allowed` says.
    public ModuleRules withModuleState(boolean allowed) {
        return new ModuleRules(allowed, globalDeclarations, importRules, declarationRules);
    }

    /// Returns these rules with `global` declarations allowed or not as `allowed` says.
    public ModuleRules withGlobalDeclarations(boolean allowed) {
        return new ModuleRules(moduleState, allowed, importRules, declarationRules);
    }

    /// Returns these rules where the modules `prefix` covers may also import the modules `importable` cover.
    public ModuleRules withImportRule(String prefix, List<String> importable) {
        return new ModuleRules(
                moduleState, globalDeclarations, added(importRules, prefix, importable), declarationRules);
    }

    /// Returns these rules where the modules `prefixes` cover also see the definition at `path` and those under it.
    public ModuleRules withDeclarationRule(String path, List<String> prefixes) {
        return new ModuleRules(moduleState, globalDeclarations, importRules, added(declarationRules, path, prefixes));
    }

    private static Map<String, SequencedSet<String>> added(
            Map<String, SequencedSet<String>> rules, String key, List<String> prefixes) {
        var copy = new LinkedHashMap<>(rules);
        copy.computeIfAbsent(key, _ -> new LinkedHashSet<>()).addAll(prefixes);
        return copy;
    }

    /// Returns the definitions `globals` as the module `moduleName` sees them: without each definition that a
    /// declaration rule of its path, or of a namespace above it, limits to prefixes none of which covers
    /// `moduleName`. Returns `globals` itself if there is no declaration rule.
    public GlobalScope scopeOf(String moduleName, GlobalScope globals) {
        if (declarationRules.isEmpty()) {
            return globals;
        }
        return new RestrictedScope(globals, path -> {
            for (var rule : declarationRules.entrySet()) {
                if (covers(rule.getKey(), path)
                        && rule.getValue().stream().noneMatch(prefix -> covers(prefix, moduleName))) {
                    return true;
                }
            }
            return false;
        });
    }

    /// Returns whether `prefix` covers the module `moduleName`: it is that name, or the name continues it with `.`.
    /// The same holds of a global path and the paths under it.
    public static boolean covers(String prefix, String moduleName) {
        return moduleName.startsWith(prefix)
                && (moduleName.length() == prefix.length() || moduleName.charAt(prefix.length()) == '.');
    }

    /// Reports what the module `moduleName`, parsed as `parsed`, declares or imports against these rules.
    void check(ParsedModule parsed, String moduleName) {
        var diagnostics = parsed.diagnostics();
        if (!moduleState || !globalDeclarations) {
            for (var item : parsed.syntax().items()) {
                checkDeclaration(item, parsed.tokens(), diagnostics);
            }
        }
        var rule = ruleOf(moduleName);
        if (rule == null) {
            return;
        }
        for (var item : parsed.syntax().items()) {
            if (item instanceof ImportDeclaration declaration
                    && rule.getValue().stream().noneMatch(prefix -> covers(prefix, declaration.moduleName()))) {
                diagnostics.report(
                        DiagnosticCode.IMPORT_REFUSED,
                        declaration.moduleSpan(),
                        moduleName,
                        declaration.moduleName(),
                        rule.getKey(),
                        rule.getValue().isEmpty()
                                ? "no module"
                                : "only the modules of " + BatchCompiler.quotedList(List.copyOf(rule.getValue())));
            }
        }
    }

    /// Returns the rule of the longest prefix that covers `moduleName`, or `null` if none does.
    private Map.@Nullable Entry<String, SequencedSet<String>> ruleOf(String moduleName) {
        Map.Entry<String, SequencedSet<String>> rule = null;
        for (var candidate : importRules.entrySet()) {
            if (covers(candidate.getKey(), moduleName)
                    && (rule == null
                            || candidate.getKey().length() > rule.getKey().length())) {
                rule = candidate;
            }
        }
        return rule;
    }

    /// Reports the `var` or `coroutine` of `item`, if module state is forbidden, and its `global`, if `global`
    /// declarations are; `tokens` are the module's, where the keywords follow the declaration's first token.
    private void checkDeclaration(TopLevelItem item, List<Token> tokens, DiagnosticBag diagnostics) {
        var declaration = Declared.of(item);
        if (declaration == null) {
            return;
        }
        var refuseGlobal = declaration.published() && !globalDeclarations;
        var refuseState = declaration.stateCode() != null && !moduleState;
        if (!refuseGlobal && !refuseState) {
            return;
        }
        var first = firstToken(item, tokens);
        if (refuseGlobal) {
            diagnostics.report(
                    DiagnosticCode.GLOBAL_DECLARATION_REFUSED,
                    tokens.get(first + 1).span(),
                    declaration.name());
        }
        var stateCode = declaration.stateCode();
        if (refuseState && stateCode != null) {
            var keyword = first + (declaration.published() ? 2 : declaration.exported() ? 1 : 0);
            diagnostics.report(stateCode, tokens.get(keyword).span(), declaration.name());
        }
    }

    /// Returns the index of the first token of `item` among `tokens`.
    private static int firstToken(TopLevelItem item, List<Token> tokens) {
        var start = item.span().start();
        var low = 0;
        var high = tokens.size() - 1;
        while (low < high) {
            var middle = (low + high) >>> 1;
            if (tokens.get(middle).span().start() < start) {
                low = middle + 1;
            } else {
                high = middle;
            }
        }
        return low;
    }

    /// What a top-level declaration is, for the rules.
    ///
    /// @param name its name
    /// @param exported whether `export` precedes it
    /// @param published whether `export global` precedes it
    /// @param stateCode the code that refuses it when module state is forbidden, or `null` if it is no state
    private record Declared(
            String name,
            boolean exported,
            boolean published,
            @Nullable DiagnosticCode stateCode) {

        /// Returns what `item` declares, or `null` if it is no declaration.
        static @Nullable Declared of(TopLevelItem item) {
            return switch (item) {
                case VariableDeclaration variable ->
                    new Declared(
                            variable.name(),
                            variable.exported(),
                            variable.published(),
                            variable.mutable() ? DiagnosticCode.MODULE_VARIABLE_FORBIDDEN : null);
                case FunctionDeclaration function ->
                    new Declared(
                            function.name(),
                            function.exported(),
                            function.published(),
                            function.coroutine() ? DiagnosticCode.MODULE_COROUTINE_FORBIDDEN : null);
                case ConstantDeclaration constant ->
                    new Declared(constant.name(), constant.exported(), constant.published(), null);
                case TypeDeclaration type -> new Declared(type.name(), type.exported(), type.published(), null);
                default -> null;
            };
        }
    }
}
