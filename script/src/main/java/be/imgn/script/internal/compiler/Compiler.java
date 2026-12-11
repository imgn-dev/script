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
import be.imgn.script.internal.semantics.ExpectedResult;
import be.imgn.script.internal.semantics.LocalVariable;
import be.imgn.script.internal.syntax.Lexer;
import be.imgn.script.internal.syntax.Parser;
import be.imgn.script.internal.syntax.SourceSpan;
import be.imgn.script.internal.syntax.SourceText;
import be.imgn.script.internal.vm.Dependency;
import be.imgn.script.internal.vm.GlobalScope;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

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
        if (!ModuleSizeCheck.check(loweredModule, globals.javaClasses(), diagnostics)) {
            return CompilationResult.failed(moduleName, source.name(), diagnostics.diagnostics());
        }
        return generate(
                moduleName,
                source.name(),
                diagnostics,
                () -> ModuleClassEmitter.emit(loweredModule, globals.javaClasses()),
                new UnitFacts(
                        boundModule.dependencies(),
                        exportedFunctionsOf(boundModule, structRecords),
                        layoutsOf(boundModule)),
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
        if (!ModuleSizeCheck.check(loweredSnippet, globals.javaClasses(), diagnostics)) {
            return CompilationResult.failed(unitName, source.name(), diagnostics.diagnostics());
        }
        return generate(
                unitName,
                source.name(),
                diagnostics,
                () -> SnippetClassEmitter.emit(loweredSnippet, globals.javaClasses()),
                new UnitFacts(boundSnippet.dependencies(), List.of(), List.of()),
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
                    emitted.valueCallTypes());
        } catch (IllegalArgumentException classFileLimitExceeded) {
            // A safety net behind ModuleSizeCheck: the Class-File API rejects a class that exceeds a JVM limit with
            // this exception, and a script must get a diagnostic, never a JVM error.
            var reason = "the class file exceeds a JVM limit (" + classFileLimitExceeded.getMessage() + ")";
            diagnostics.report(DiagnosticCode.MODULE_TOO_LARGE, SourceSpan.emptyAt(limitOffset), reason);
            return CompilationResult.failed(unitName, sourceName, diagnostics.diagnostics());
        }
    }

    /// What a compilation result records about a checked unit besides its classes: the global definitions it uses, and
    /// for a module, its exported functions and the layouts of its types.
    private record UnitFacts(
            List<Dependency> dependencies, List<ExportedFunction> exportedFunctions, List<LayoutDescription> layouts) {}
}
