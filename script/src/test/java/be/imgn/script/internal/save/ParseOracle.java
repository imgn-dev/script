package be.imgn.script.internal.save;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Engine;
import be.imgn.script.InvalidSaveException;
import be.imgn.script.SavedVm;
import be.imgn.script.internal.runtime.support.ProbeBudget;
import org.jspecify.annotations.Nullable;

/// The oracle of the hostile-input tests for `parse` (milestone 7 design 16.5, plan interim rules): parsing any
/// bytes either succeeds or throws [InvalidSaveException], nothing else, and allocates at most 64 bytes per byte of
/// input plus a constant, measured on the parsing thread. Any other throwable escapes to the test, which fails.
final class ParseOracle {

    /// The bytes a parse may allocate whatever its input: the exception, its message and stack trace, and the
    /// decoder's fixed tables.
    static final long ALLOCATION_CONSTANT = 64 * 1024;

    static {
        // The first parse initialises classes and the API's factory, which a bound per input does not cover.
        SavedVm.parse(Engine.builder().build().newVm(_ -> {}).save());
        try {
            SavedVm.parse(new byte[] {1});
        } catch (InvalidSaveException expected) {
            // Warmed up.
        }
    }

    private ParseOracle() {}

    /// Parses `bytes` and returns the exception it threw, or `null` if it parsed, after checking the allocation.
    /// A parse over the bound is measured again: the first run of a code path links its call sites and loads its
    /// classes once per JVM, which is no allocation of the input's.
    static @Nullable InvalidSaveException parse(byte[] bytes) {
        var first = new Measured(bytes);
        if (first.allocated <= bound(bytes.length)) {
            return first.failure;
        }
        var second = new Measured(bytes);
        assertThat(second.allocated)
                .as("bytes allocated parsing %d bytes", bytes.length)
                .isLessThanOrEqualTo(bound(bytes.length));
        return second.failure;
    }

    /// Returns the most a parse of `length` bytes may allocate.
    static long bound(int length) {
        return (long) ProbeBudget.UNITS_PER_INPUT_BYTE * length + ALLOCATION_CONSTANT;
    }

    /// Parses `bytes`, which must be rejected, and returns the exception.
    static InvalidSaveException rejected(byte[] bytes) {
        var failure = parse(bytes);
        if (failure == null) {
            throw new AssertionError("the save is accepted; it must be rejected");
        }
        return failure;
    }

    /// One parse and what it allocated on this thread.
    private static final class Measured {

        private final @Nullable InvalidSaveException failure;
        private final long allocated;

        Measured(byte[] bytes) {
            InvalidSaveException thrown = null;
            var before = AllocationMeter.allocatedBytes();
            try {
                SavedVm.parse(bytes);
            } catch (InvalidSaveException exception) {
                thrown = exception;
            }
            allocated = AllocationMeter.allocatedBytes() - before;
            failure = thrown;
        }
    }
}
