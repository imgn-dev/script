package be.imgn.script.internal.compiler;

import be.imgn.script.Source;
import be.imgn.script.internal.codegen.ModuleClassEmitter;
import be.imgn.script.internal.codegen.ModuleSizeCheck;
import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.lowering.Lowerer;
import be.imgn.script.internal.semantics.Checker;
import be.imgn.script.internal.syntax.Lexer;
import be.imgn.script.internal.syntax.Parser;
import be.imgn.script.internal.syntax.SourceSpan;
import be.imgn.script.internal.syntax.SourceText;
import java.util.List;

/// Runs the compiler stages on one module: lexer, parser, checker and, when there is no error, lowering and code
/// generation.
///
/// The checker runs even after syntax errors (on the statements that parsed), so that one run reports as many
/// problems as possible.
public final class Compiler {

    private Compiler() {}

    public static CompilationResult compile(Source source, String moduleName) {
        var sourceText = new SourceText(source.name(), source.text());
        var diagnostics = new DiagnosticBag(sourceText);
        var tokens = Lexer.tokenize(sourceText, diagnostics);
        var syntax = Parser.parse(sourceText, tokens, diagnostics);
        var boundModule = Checker.check(syntax, moduleName, diagnostics);
        if (diagnostics.hasErrors()) {
            return new CompilationResult(moduleName, source.name(), diagnostics.diagnostics(), List.of());
        }
        var loweredModule = Lowerer.lower(boundModule);
        if (!ModuleSizeCheck.check(loweredModule, diagnostics)) {
            return new CompilationResult(moduleName, source.name(), diagnostics.diagnostics(), List.of());
        }
        try {
            var moduleClass = new GeneratedClass(
                    ModuleClassEmitter.classNameOf(moduleName), ModuleClassEmitter.emit(loweredModule));
            return new CompilationResult(moduleName, source.name(), diagnostics.diagnostics(), List.of(moduleClass));
        } catch (IllegalArgumentException classFileLimitExceeded) {
            // A safety net behind ModuleSizeCheck: the Class-File API rejects a class that exceeds a JVM limit with
            // this exception, and a script must get a diagnostic, never a JVM error.
            var reason = "the class file exceeds a JVM limit (" + classFileLimitExceeded.getMessage() + ")";
            diagnostics.report(DiagnosticCode.MODULE_TOO_LARGE, SourceSpan.emptyAt(0), reason);
            return new CompilationResult(moduleName, source.name(), diagnostics.diagnostics(), List.of());
        }
    }
}
