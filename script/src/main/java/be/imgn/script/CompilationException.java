package be.imgn.script;

import java.io.Serial;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// Thrown when a source does not compile. It carries every diagnostic the compiler reported, so that a host can show
/// them all at once.
///
/// @since 0.1.0
public final class CompilationException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    /// The diagnostics. Records are not serializable, so the field is transient, and `null` in a deserialized
    /// exception.
    private final transient @Nullable List<Diagnostic> diagnostics;

    CompilationException(String sourceName, List<Diagnostic> diagnostics) {
        super(describe(sourceName, diagnostics));
        this.diagnostics = List.copyOf(diagnostics);
    }

    /// Returns every diagnostic reported for the source, errors and warnings, in the order they were reported.
    ///
    /// @return the diagnostics; empty only for an exception that went through Java serialization, which does not
    ///     keep them (its message still lists them)
    /// @since 0.1.0
    public List<Diagnostic> diagnostics() {
        return diagnostics == null ? List.of() : diagnostics;
    }

    private static String describe(String sourceName, List<Diagnostic> diagnostics) {
        var errorCount = diagnostics.stream()
                .filter(diagnostic -> diagnostic.severity() == Diagnostic.Severity.ERROR)
                .count();
        var description = new StringBuilder();
        description
                .append("compilation of '")
                .append(sourceName)
                .append("' failed with ")
                .append(errorCount);
        description.append(errorCount == 1 ? " error" : " errors");
        for (var diagnostic : diagnostics) {
            description.append('\n').append(diagnostic);
        }
        return description.toString();
    }
}
