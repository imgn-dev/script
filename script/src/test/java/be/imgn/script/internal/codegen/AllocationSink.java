package be.imgn.script.internal.codegen;

import be.imgn.script.testsuite.fixtures.Position;
import org.jspecify.annotations.Nullable;

/// The Java side of the record crossing that [AllocationProbe] measures: a static method that keeps the record it
/// receives, so that the record escapes and no compiler can leave it unallocated, and does nothing else, so that
/// what a call allocates is the record alone.
public final class AllocationSink {

    private static @Nullable Position kept;

    private AllocationSink() {}

    /// Keeps `position` until the next call.
    ///
    /// @param position the record to keep
    public static void keep(Position position) {
        kept = position;
    }

    /// Returns the record the last call kept, so that a reader of the field exists.
    static @Nullable Position kept() {
        return kept;
    }
}
