package be.imgn.script.internal.compiler;

import be.imgn.script.Diagnostic;
import java.util.List;

/// What compiling one module produced: its diagnostics, and its classes when there was no error.
///
/// @param moduleName the module's name
/// @param sourceName the name of the source it was compiled from
/// @param diagnostics every error and warning, in report order
/// @param classes the generated classes; empty when there is an error
public record CompilationResult(
        String moduleName, String sourceName, List<Diagnostic> diagnostics, List<GeneratedClass> classes) {

    public CompilationResult {
        diagnostics = List.copyOf(diagnostics);
        classes = List.copyOf(classes);
    }

    public boolean hasErrors() {
        return diagnostics.stream().anyMatch(diagnostic -> diagnostic.severity() == Diagnostic.Severity.ERROR);
    }
}
