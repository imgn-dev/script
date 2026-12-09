package be.imgn.script.internal.compiler;

import be.imgn.script.Diagnostic;
import java.util.Comparator;
import java.util.List;

/// The order in which the API lists diagnostics (design 11.2): source order, as an editor shows them.
///
/// The compiler stages report in their own order (the parser before the checker, a function's header before its
/// body), which [CompilationResult] keeps; the API sorts at its boundary.
public final class DiagnosticOrder {

    private static final Comparator<Diagnostic> BY_START =
            Comparator.comparingInt(diagnostic -> diagnostic.location().startOffset());

    private DiagnosticOrder() {}

    /// Returns `diagnostics` sorted by start offset; diagnostics that start at the same offset keep their order.
    ///
    /// @return an unmodifiable list
    public static List<Diagnostic> sorted(List<Diagnostic> diagnostics) {
        // A sequential stream's sort is stable.
        return diagnostics.stream().sorted(BY_START).toList();
    }
}
