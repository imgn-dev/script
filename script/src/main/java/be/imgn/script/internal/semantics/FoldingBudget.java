package be.imgn.script.internal.semantics;

/// The folding budget of one compilation (design 3.2): every string the constant folder builds and every string
/// comparison it evaluates is charged to it before it is done, so that a hostile script cannot make folding allocate
/// or work without bound. Once an operation would exceed it, it is exhausted for the rest of the compilation.
final class FoldingBudget {

    /// The budget, in modified UTF-8 bytes.
    static final long LIMIT = 1L << 20;

    private long remaining = LIMIT;
    private boolean exhausted;
    private boolean exhaustionReported;

    /// Charges `bytes`; returns `false`, and exhausts the budget, if they exceed what remains.
    boolean charge(long bytes) {
        if (exhausted || bytes > remaining) {
            exhausted = true;
            return false;
        }
        remaining -= bytes;
        return true;
    }

    /// Returns `true` the first time it is called: the exhaustion is reported once per compilation.
    boolean firstExhaustionReport() {
        var first = !exhaustionReported;
        exhaustionReported = true;
        return first;
    }
}
