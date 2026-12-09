package be.imgn.script.internal.compiler;

import be.imgn.script.Diagnostic;
import be.imgn.script.internal.vm.Dependency;
import java.util.List;

/// What compiling one module or snippet produced: its diagnostics, and its classes, linkage list and dependencies when
/// there was no error.
///
/// @param moduleName the module's name, or `<snippet>` for a snippet, which names its class loader
/// @param sourceName the name of the source it was compiled from
/// @param diagnostics every error and warning, in report order
/// @param classes the generated classes; empty when there is an error
/// @param linkage the VM objects the classes use, which installation resolves; entry `i` is the object their linkage
///     constants of index `i` load (design 2.4)
/// @param dependencies the global definitions the unit uses, with the signatures it was compiled against, in the
///     order of their first use in the source (design 4.2); empty when there is an error
/// @param exportedFunctions the exported functions of a module, in source order; empty for a snippet and when there
///     is an error
public record CompilationResult(
        String moduleName,
        String sourceName,
        List<Diagnostic> diagnostics,
        List<GeneratedClass> classes,
        List<LinkageRequest> linkage,
        List<Dependency> dependencies,
        List<ExportedFunction> exportedFunctions) {

    public CompilationResult {
        diagnostics = List.copyOf(diagnostics);
        classes = List.copyOf(classes);
        linkage = List.copyOf(linkage);
        dependencies = List.copyOf(dependencies);
        exportedFunctions = List.copyOf(exportedFunctions);
    }

    /// Returns the result of a compilation that produced no class, because of its errors.
    static CompilationResult failed(String moduleName, String sourceName, List<Diagnostic> diagnostics) {
        return new CompilationResult(moduleName, sourceName, diagnostics, List.of(), List.of(), List.of(), List.of());
    }

    public boolean hasErrors() {
        return diagnostics.stream().anyMatch(diagnostic -> diagnostic.severity() == Diagnostic.Severity.ERROR);
    }
}
