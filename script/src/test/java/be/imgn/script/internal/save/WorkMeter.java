package be.imgn.script.internal.save;

import be.imgn.script.internal.runtime.support.RuntimeHooks;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/// Counts the work of a save, as [RuntimeHooks#SAVE_WORK] measures it, and holds it within a bound linear in the
/// save's size: deterministic where a time bound depends on the machine and the load of the build. Past its
/// bound the meter throws, so that an exponential walk ends at once rather than running for hours; it also keeps
/// the overrun, so that a caller that catches the error, as a restore does, still fails.
final class WorkMeter implements RuntimeHooks.Hook {

    /// The units of work a byte of the save may cost. A sequence takes at least a byte to describe in the type
    /// table or the values, and a map key at least a byte; a string's character is a byte, which a unit counts
    /// each time a decode reads it, and a restore decodes a save three times (the parse, and the matcher's two
    /// passes); a name a lookup builds or compares costs a unit a character, once per name.
    static final int UNITS_PER_BYTE = 8;

    /// The units of work any save may cost besides: the sequences of a schema's types with few values.
    static final int CONSTANT_UNITS = 1_024;

    private final long bound;
    private long work;
    private boolean exceeded;

    private WorkMeter(long bound) {
        this.bound = bound;
    }

    /// Runs `action` on the current thread with a meter of the bound of `bytes` bytes, and returns its result
    /// and the work it took.
    ///
    /// @throws AssertionError if the work went past the bound, whatever `action` did with the meter's error
    static <T extends @Nullable Object> Measured<T> measure(long bytes, Supplier<T> action) {
        return measure(bytes, UNITS_PER_BYTE, action);
    }

    /// Runs `action` as [#measure(long, Supplier)] does, with a meter of `unitsPerByte` units a byte of the
    /// save and [#CONSTANT_UNITS] besides.
    ///
    /// @throws AssertionError if the work went past the bound, whatever `action` did with the meter's error
    static <T extends @Nullable Object> Measured<T> measure(long bytes, long unitsPerByte, Supplier<T> action) {
        var meter = new WorkMeter(unitsPerByte * bytes + CONSTANT_UNITS);
        RuntimeHooks.install(meter);
        T result;
        try {
            result = action.get();
        } finally {
            RuntimeHooks.remove();
        }
        if (meter.exceeded) {
            throw new AssertionError("the work went past the bound of " + meter.bound + " units, linear in the " + bytes
                    + " bytes of the save");
        }
        return new Measured<>(result, meter.work);
    }

    @Override
    public void reached(String point) {
        reached(point, 1);
    }

    @Override
    public void reached(String point, long units) {
        if (!point.equals(RuntimeHooks.SAVE_WORK)) {
            return;
        }
        work += units;
        if (work > bound) {
            exceeded = true;
            throw new AssertionError("the work of the save went past " + bound + " units");
        }
    }

    /// The result of a measured action, and its work.
    ///
    /// @param result what the action returned
    /// @param work the units of work it took
    record Measured<T extends @Nullable Object>(T result, long work) {}
}
