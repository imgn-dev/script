package be.imgn.script;

import be.imgn.script.internal.compiler.DiagnosticOrder;
import java.io.Serial;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/// Thrown when a source does not compile. It carries every diagnostic the compiler reported, so that a host can show
/// them all at once.
///
/// @since 0.1.0
public final class CompilationException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    /// The diagnostics, in source order. Records are not serializable, so the field is transient, and `null` in a
    /// deserialized exception.
    private final transient @Nullable List<Diagnostic> diagnostics;

    private CompilationException(String quotedSourceNames, List<Diagnostic> sortedDiagnostics) {
        super(describe(quotedSourceNames, sortedDiagnostics));
        this.diagnostics = sortedDiagnostics;
    }

    /// Creates the exception for the diagnostics of `sourceName`, given in any order.
    static CompilationException of(String sourceName, List<Diagnostic> diagnostics) {
        return new CompilationException("'" + sourceName + "'", DiagnosticOrder.sorted(diagnostics));
    }

    /// Creates the exception for a batch whose sources, in dependency order, have the diagnostics
    /// `diagnosticsBySource`, each source's in any order: they are listed source after source, each source's in
    /// source order, and the message names the sources with errors.
    static CompilationException ofBatch(Map<String, List<Diagnostic>> diagnosticsBySource) {
        var all = new ArrayList<Diagnostic>();
        var failing = new ArrayList<String>();
        for (var entry : diagnosticsBySource.entrySet()) {
            var sorted = DiagnosticOrder.sorted(entry.getValue());
            all.addAll(sorted);
            if (sorted.stream().anyMatch(diagnostic -> diagnostic.severity() == Diagnostic.Severity.ERROR)) {
                failing.add("'" + entry.getKey() + "'");
            }
        }
        return new CompilationException(namesOf(failing), List.copyOf(all));
    }

    /// Returns every diagnostic reported for the source, errors and warnings, in source order: by start, then in the
    /// order they were reported. For a batch ([Engine#compileAll(List, VmDefinitions)]), those of each source
    /// compiled, source after source in dependency order.
    ///
    /// @return the diagnostics; empty only for an exception that went through Java serialization, which does not
    ///     keep them (its message still lists them)
    /// @since 0.1.0
    public List<Diagnostic> diagnostics() {
        return diagnostics == null ? List.of() : diagnostics;
    }

    /// Returns `'a'`, `'a' and 'b'`, or `'a', 'b' and 'c'`.
    private static String namesOf(List<String> quotedNames) {
        if (quotedNames.size() < 2) {
            return String.join("", quotedNames);
        }
        var allButLast = quotedNames.subList(0, quotedNames.size() - 1);
        return String.join(", ", allButLast) + " and " + quotedNames.getLast();
    }

    private static String describe(String quotedSourceNames, List<Diagnostic> diagnostics) {
        var errorCount = diagnostics.stream()
                .filter(diagnostic -> diagnostic.severity() == Diagnostic.Severity.ERROR)
                .count();
        var description = new StringBuilder();
        description
                .append("compilation of ")
                .append(quotedSourceNames)
                .append(" failed with ")
                .append(errorCount);
        description.append(errorCount == 1 ? " error" : " errors");
        for (var diagnostic : diagnostics) {
            description.append('\n').append(diagnostic);
        }
        return description.toString();
    }
}
