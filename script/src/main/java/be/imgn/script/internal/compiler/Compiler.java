package be.imgn.script.internal.compiler;

import be.imgn.script.Diagnostic;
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
import be.imgn.script.internal.semantics.BoundSnippet;
import be.imgn.script.internal.semantics.Checker;
import be.imgn.script.internal.semantics.CompilingModule;
import be.imgn.script.internal.semantics.ExpectedResult;
import be.imgn.script.internal.semantics.FunctionSymbol;
import be.imgn.script.internal.semantics.LocalVariable;
import be.imgn.script.internal.semantics.ModulePublications;
import be.imgn.script.internal.semantics.ModuleScope;
import be.imgn.script.internal.semantics.SymbolRecorder;
import be.imgn.script.internal.syntax.Lexer;
import be.imgn.script.internal.syntax.Parser;
import be.imgn.script.internal.syntax.SnippetSyntax;
import be.imgn.script.internal.syntax.SourceSpan;
import be.imgn.script.internal.syntax.SourceText;
import be.imgn.script.internal.syntax.Token;
import be.imgn.script.internal.vm.DeepLayoutFingerprint;
import be.imgn.script.internal.vm.DefinitionFingerprint;
import be.imgn.script.internal.vm.Dependency;
import be.imgn.script.internal.vm.GlobalScope;
import be.imgn.script.internal.vm.ModuleInterface;
import be.imgn.script.internal.vm.ModuleStateSchema;
import be.imgn.script.internal.vm.Publication;
import be.imgn.script.internal.vm.ReloadScope;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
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
        return compile(source, ParsedModule.parse(source), moduleName, globals, settings)
                .result();
    }

    /// Compiles `parsed`, the source `source` parsed, as the module `moduleName` with the settings `settings`,
    /// resolving global names against `globals`, which must not change if the compilation's analysis is asked for
    /// ([ModuleCompilation#analysis()]).
    public static ModuleCompilation compile(
            Source source, ParsedModule parsed, String moduleName, GlobalScope globals, CompilerSettings settings) {
        var visible = settings.moduleRules().scopeOf(moduleName, globals);
        // The types of other modules are named with their module in every diagnostic (milestone 6 design 6.2).
        var result = CompilingModule.compile(
                moduleName, () -> compileParsed(source, parsed, moduleName, visible, settings, null));
        return new ModuleCompilation(result, source, moduleName, parsed, visible, settings);
    }

    /// Analyses `source` as the module `moduleName` for an editor (milestone 9 design 6): compiles it as
    /// [#compile(Source, String, GlobalScope, CompilerSettings)] does, every phase with its diagnostics, and keeps
    /// its comments, its syntax tree and the symbols its names resolve to. Nothing is installed, and no class is
    /// defined or run.
    public static Analysis analyze(Source source, String moduleName, GlobalScope globals, CompilerSettings settings) {
        var visible = settings.moduleRules().scopeOf(moduleName, globals);
        return CompilingModule.compile(moduleName, () -> {
            var parsed = ParsedModule.parse(source);
            var symbols = new SymbolRecorder(parsed.text(), parsed.tokens(), moduleName, visible);
            var result = compileParsed(source, parsed, moduleName, visible, settings, symbols);
            return new Analysis(parsed, result.diagnostics(), symbols);
        });
    }

    /// Returns the analysis of `parsed`, compiled as the module `moduleName` against `globals` with `settings`,
    /// which reported `diagnostics`: as [#analyze] finds it, by checking `parsed` again with a [SymbolRecorder],
    /// since the binders are what records the symbols, and nothing after them reports to it. The diagnostics of
    /// checking it again, those already reported, are left out.
    static Analysis analysisOf(
            ParsedModule parsed,
            String moduleName,
            GlobalScope globals,
            CompilerSettings settings,
            List<Diagnostic> diagnostics) {
        return CompilingModule.compile(moduleName, () -> {
            var symbols = new SymbolRecorder(parsed.text(), parsed.tokens(), moduleName, globals);
            var again = new DiagnosticBag(parsed.text());
            Checker.check(parsed.syntax(), moduleName, globals, again, settings.aliasWriteCheck(), symbols);
            return new Analysis(parsed, diagnostics, symbols);
        });
    }

    /// Checks and, without errors, lowers and generates `parsed`, the module `moduleName` parsed from `source`,
    /// reporting each name it resolves to `symbols` if not `null`.
    private static CompilationResult compileParsed(
            Source source,
            ParsedModule parsed,
            String moduleName,
            GlobalScope globals,
            CompilerSettings settings,
            @Nullable SymbolRecorder symbols) {
        var diagnostics = parsed.diagnostics();
        var syntax = parsed.syntax();
        settings.moduleRules().check(parsed, moduleName);
        var boundModule = Checker.check(syntax, moduleName, globals, diagnostics, settings.aliasWriteCheck(), symbols);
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
                        interfaceOf(moduleName, boundModule, parsed.tokens()),
                        boundModule.imports(),
                        boundModule.interfaceUses(),
                        publicationsOf(boundModule.publications()),
                        boundModule.publications().uses(),
                        stateSchema,
                        globals,
                        source,
                        null),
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
        var sourceText = new SourceText(source.name(), source.text());
        var diagnostics = new DiagnosticBag(sourceText);
        var tokens = Lexer.tokenize(sourceText, diagnostics);
        var syntax = Parser.parseSnippet(sourceText, tokens, diagnostics);
        var boundSnippet = Checker.checkSnippet(syntax, expected, globals, diagnostics, settings.aliasWriteCheck());
        return generateSnippet(source, syntax, boundSnippet, diagnostics, null, globals, settings);
    }

    /// Compiles `source` as a snippet that must produce `expected` in the scope of the installed module whose state
    /// schema is `installed` and whose source is `moduleSource` (milestone 9 design 5.2), with the settings
    /// `settings`, resolving global names against `globals`, a VM's live definitions on its thread. The module's
    /// source is checked again to rebuild its top-level scope, its own diagnostics left out, against the
    /// definitions without its interface and its publications ([ReloadScope]), nor what the engine's declaration
    /// rules hide from it, as it was compiled: the paths it published are its own declarations, never another
    /// definer's. The snippet sees its private and exported names, its imports, then the global scope as the
    /// module sees it, and calls its functions and uses its variables through the module's installation, never
    /// through its class. The result's unit is a snippet's, as
    /// [#compileSnippet(Source, ExpectedResult, GlobalScope, CompilerSettings)] makes it.
    ///
    /// @throws IllegalStateException if the module's source no longer compiles against `globals`, or a function,
    ///     variable or type it rebinds differs from the installation's ([ModuleScopeChecks])
    public static CompilationResult compileInModule(
            Source source,
            ExpectedResult expected,
            Source moduleSource,
            ModuleStateSchema installed,
            GlobalScope globals,
            CompilerSettings settings) {
        var moduleName = installed.moduleName();
        return CompilingModule.compile(moduleName, () -> {
            var ownScope = settings.moduleRules().scopeOf(moduleName, new ReloadScope(globals, Set.of(moduleName)));
            var scope = moduleScopeOf(moduleSource, moduleName, ownScope, settings);
            var sourceText = new SourceText(source.name(), source.text());
            var diagnostics = new DiagnosticBag(sourceText);
            var tokens = Lexer.tokenize(sourceText, diagnostics);
            var syntax = Parser.parseSnippet(sourceText, tokens, diagnostics);
            var boundSnippet = scope.bindSnippet(syntax, expected, diagnostics);
            var compiled = generateSnippet(source, syntax, boundSnippet, diagnostics, moduleName, globals, settings);
            if (!compiled.hasErrors()) {
                ModuleScopeChecks.check(scope.module(), installed, compiled.linkage());
            }
            return compiled;
        });
    }

    /// Returns the top-level scope of the module `moduleName` whose source is `moduleSource`, checked again against
    /// `globals` with `settings`.
    ///
    /// @throws IllegalStateException if the source has errors against `globals`, naming the first
    private static ModuleScope moduleScopeOf(
            Source moduleSource, String moduleName, GlobalScope globals, CompilerSettings settings) {
        var moduleText = new SourceText(moduleSource.name(), moduleSource.text());
        var moduleDiagnostics = new DiagnosticBag(moduleText);
        var moduleTokens = Lexer.tokenize(moduleText, moduleDiagnostics);
        var moduleSyntax = Parser.parse(moduleText, moduleTokens, moduleDiagnostics);
        var scope = ModuleScope.check(moduleSyntax, moduleName, globals, moduleDiagnostics, settings.aliasWriteCheck());
        if (moduleDiagnostics.hasErrors()) {
            var firstError = moduleDiagnostics.diagnostics().stream()
                    .filter(diagnostic -> diagnostic.severity() == Diagnostic.Severity.ERROR)
                    .findFirst()
                    .map(Diagnostic::message)
                    .orElse("");
            throw new IllegalStateException("the scope of module '" + moduleName
                    + "' cannot be rebuilt: its source no longer compiles against the VM's definitions: " + firstError);
        }
        return scope;
    }

    /// Lowers and generates `boundSnippet`, the snippet `source` checked as `syntax` with its problems in
    /// `diagnostics`, in the scope of the module `scopeModule`, `null` for the global scope, unless it has errors.
    private static CompilationResult generateSnippet(
            Source source,
            SnippetSyntax syntax,
            BoundSnippet boundSnippet,
            DiagnosticBag diagnostics,
            @Nullable String scopeModule,
            GlobalScope globals,
            CompilerSettings settings) {
        var unitName = ScriptStacks.SNIPPET_NAME;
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
                () -> SnippetClassEmitter.emit(loweredSnippet, globals.javaClasses(), settings.metered(), scopeModule),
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
                        globals,
                        null,
                        consoleResultOf(boundSnippet)),
                syntax.body().span().start());
    }

    /// Returns the hidden variable that holds the value of `snippet`, a console snippet with a value, as its unit
    /// links it (milestone 9 design 5.2); `null` for any other snippet.
    private static ModuleStateSchema.@Nullable Variable consoleResultOf(BoundSnippet snippet) {
        var variable = snippet.consoleResult();
        if (variable == null) {
            return null;
        }
        var type = variable.type();
        return new ModuleStateSchema.Variable(
                variable.name(),
                type,
                true,
                false,
                StateSchemas.cellNamesOf(variable, new Layouts()),
                new DeepLayoutFingerprint().ofType(type));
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
                        HostBridges.typeWithoutRecord(function.symbol(), structRecords),
                        HostBridges.typeThatCannotCross(function.symbol(), structRecords)))
                .toList();
    }

    /// Returns the interface of `module`, the module `moduleName` checked from `tokens`: its exports with their
    /// fingerprints and the locations of their declarations (milestone 9 design 6.1), and the fingerprints of its
    /// publications (milestone 6 design 6.5, 7.2).
    private static ModuleInterface interfaceOf(String moduleName, BoundModule module, List<Token> tokens) {
        return ModuleInterface.of(
                moduleName,
                module.exports(),
                InterfaceFingerprints.of(moduleName, module.exports()),
                InterfaceFingerprints.ofPublications(
                        moduleName, module.publications().published()),
                module.imports().stream().map(ModuleInterface::moduleName).toList(),
                module.source().name(),
                DeclarationLocations.of(module, tokens));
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
                    facts.stateSchema(),
                    facts.source(),
                    facts.consoleResult());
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
                case LinkageRequest.ModuleMethod method -> method.module();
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
    /// `linkage` reaches without a name, each once: the methods and operators it calls, and the coroutine
    /// functions it starts, by their start methods. A variable it links is always named. A function a folded
    /// constant holds needs no use of its own: the constant's fingerprint names it by its identity and its type,
    /// which the exporting module, compiled against the same definitions, resolved.
    private static List<DefinitionFingerprint> interfaceUses(
            List<DefinitionFingerprint> namedUses, List<LinkageRequest> linkage, GlobalScope globals) {
        var uses = new LinkedHashMap<String, DefinitionFingerprint>();
        for (var use : namedUses) {
            uses.putIfAbsent(use.module() + "." + use.key(), use);
        }
        for (var request : linkage) {
            if (request instanceof LinkageRequest.ImportedFunction function) {
                var use =
                        fingerprintIn(globals, function.module(), FunctionSymbol.functionNameOf(function.methodName()));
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
    /// the modules it imports, the fingerprints of the exports of other modules it names, its state schema and its
    /// source; the definitions it was compiled against; and for a console snippet, its hidden result variable.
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
            GlobalScope globals,
            @Nullable Source source,
            ModuleStateSchema.@Nullable Variable consoleResult) {}
}
