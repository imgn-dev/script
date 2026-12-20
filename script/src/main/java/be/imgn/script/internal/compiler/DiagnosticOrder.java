package be.imgn.script.internal.compiler;

import be.imgn.script.Diagnostic;
import java.util.Comparator;
import java.util.List;

/// The order in which the API lists diagnostics (design 3.6): source order, as an editor shows them.
///
/// The compiler stages report in their own order (the parser before the checker, a function's header before its
/// body), which [CompilationResult] keeps; the API sorts at its boundary.
public final class DiagnosticOrder {

    /// The order of [Diagnostic#sourceOrder()]: the whole program's diagnostics first, then by source name, the
    /// whole source's first in each source, then by start offset.
    public static final Comparator<Diagnostic> SOURCE_ORDER =
            Comparator.comparing(DiagnosticOrder::sourceName).thenComparingInt(DiagnosticOrder::start);

    /// The key of a diagnostic without a location, before every source's, that named `""` included.
    private static final int NO_LOCATION = -2;

    /// The key of a diagnostic without a position, before every positioned one of its source.
    private static final int NO_POSITION = -1;

    private DiagnosticOrder() {}

    /// Returns `diagnostics` sorted in source order; diagnostics at the same position keep their order.
    ///
    /// @return an unmodifiable list
    public static List<Diagnostic> sorted(List<Diagnostic> diagnostics) {
        // A sequential stream's sort is stable.
        return diagnostics.stream().sorted(SOURCE_ORDER).toList();
    }

    private static String sourceName(Diagnostic diagnostic) {
        var location = diagnostic.location();
        return location == null ? "" : location.sourceName();
    }

    private static int start(Diagnostic diagnostic) {
        var location = diagnostic.location();
        if (location == null) {
            return NO_LOCATION;
        }
        return location.hasPosition() ? location.startOffset() : NO_POSITION;
    }
}
