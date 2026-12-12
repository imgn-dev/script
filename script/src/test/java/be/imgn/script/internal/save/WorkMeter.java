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

    /// The meter installed on each thread, while [#measure(long, long, Supplier)] runs.
    private static final ThreadLocal<WorkMeter> CURRENT = new ThreadLocal<>();

    private final long bound;
    private long work;
    private boolean exceeded;
    private boolean paused;

    /// The meter of a save [#measureSave(Supplier)] counts apart, while it runs.
    private @Nullable WorkMeter inner;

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
        CURRENT.set(meter);
        T result;
        try {
            result = action.get();
        } finally {
            CURRENT.remove();
            RuntimeHooks.remove();
        }
        if (meter.exceeded) {
            throw new AssertionError("the work went past the bound of " + meter.bound + " units, linear in the " + bytes
                    + " bytes of the save");
        }
        return new Measured<>(result, meter.work);
    }

    /// Runs `action` without counting its work, for what a test repeats only to measure something else, and
    /// returns its result.
    static <T> T unmetered(Supplier<T> action) {
        var meter = CURRENT.get();
        if (meter == null || meter.paused) {
            return action.get();
        }
        meter.paused = true;
        try {
            return action.get();
        } finally {
            meter.paused = false;
        }
    }

    /// Runs `save`, which saves a VM, with a count of its own, apart from the work of the enclosing meter if any,
    /// and checks that it took at most [#UNITS_PER_BYTE] units a byte of the save it returns and
    /// [#CONSTANT_UNITS] besides. The enclosing meter's bound also stops it, so that a walk that does not end
    /// fails at once.
    ///
    /// @throws AssertionError if the save's work went past its bound
    static byte[] measureSave(Supplier<byte[]> save) {
        var outer = CURRENT.get();
        var own = new WorkMeter(outer == null ? Long.MAX_VALUE : outer.bound);
        byte[] bytes;
        if (outer == null) {
            RuntimeHooks.install(own);
            CURRENT.set(own);
            try {
                bytes = save.get();
            } finally {
                CURRENT.remove();
                RuntimeHooks.remove();
            }
        } else {
            var previous = outer.inner;
            outer.inner = own;
            try {
                bytes = save.get();
            } finally {
                outer.inner = previous;
            }
        }
        var bound = (long) UNITS_PER_BYTE * bytes.length + CONSTANT_UNITS;
        if (own.exceeded || own.work > bound) {
            throw new AssertionError("the save of " + bytes.length + " bytes took " + own.work
                    + " units of work, past its bound of " + bound);
        }
        return bytes;
    }

    @Override
    public void reached(String point) {
        reached(point, 1);
    }

    @Override
    public void reached(String point, long units) {
        if (paused || !point.equals(RuntimeHooks.SAVE_WORK)) {
            return;
        }
        var counting = inner;
        if (counting != null) {
            counting.reached(point, units);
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
