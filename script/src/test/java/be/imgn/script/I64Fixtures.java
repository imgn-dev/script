package be.imgn.script;

import java.util.function.LongUnaryOperator;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/// Java types the tests of `i64` at the host boundary use: a declared class with `long` members, records with
/// `long` components, and host interfaces with `long` parameters and results. A declared class must be public, and
/// so must the class it is nested in.
public final class I64Fixtures {

    private I64Fixtures() {}

    /// An entity handle, which the owner's entity component system packs into a `long`.
    public record Entity(long handle, int hp) {}

    /// A record whose components a host array of structs flattens into a `long[]`, an `int[]` and a `float[]`.
    public record Body(long owner, int hp, float speed) {}

    /// A world of entities, declared as a class: `long` parameters and results are `i64`. The test suite's
    /// `JavaNumbers` has `long` fields.
    @NullMarked
    public static final class World {

        /// The next handle the world gives.
        private long next = 1L << 40;

        /// Creates a world.
        public World() {}

        /// Returns a new handle.
        public long spawn() {
            return next++;
        }

        /// Skips `count` handles.
        public void skip(long count) {
            next += count;
        }

        /// Returns `handle` with its generation, the high 32 bits, raised by one.
        public static long recycled(long handle) {
            return handle + (1L << 32);
        }

        /// Returns the low 32 bits of `handle`, its index.
        public static int indexOf(long handle) {
            return (int) handle;
        }

        /// Returns half of `value`.
        public static float half(float value) {
            return value / 2;
        }

        /// Returns `handle` boxed, or `null` for a negative one.
        public static @Nullable Long boxed(long handle) {
            return handle < 0 ? null : handle;
        }

        /// Returns the index of `handle` boxed: a boxed `Integer`, which scripts see as an opaque value.
        public static Integer boxedIndex(long handle) {
            return (int) handle;
        }

        /// Returns `boxed` unboxed, or 0 for `null`: a boxed `Long` parameter, which takes an opaque value.
        public static long orZero(@Nullable Long boxed) {
            return boxed == null ? 0 : boxed;
        }

        /// Returns `operator` applied to `value`: Java calls a script function back with a `long`.
        public static long apply(LongUnaryOperator operator, long value) {
            return operator.applyAsLong(value);
        }

        /// Parses `text` as a `long`; a script maps [NumberFormatException] to a result.
        public static long parse(String text) {
            return Long.parseLong(text);
        }

        /// Returns which overload ran: `pick(long)`.
        public static String pick(long value) {
            return "pick(long)";
        }

        /// Returns which overload ran: `pick(int)`.
        public static String pick(int value) {
            return "pick(int)";
        }

        /// Returns which overload ran: `pick(double)`.
        public static String pick(double value) {
            return "pick(double)";
        }

        /// Returns which overload ran: `wide(long)`.
        public static String wide(long value) {
            return "wide(long)";
        }

        /// Returns which overload ran: `wide(double)`.
        public static String wide(double value) {
            return "wide(double)";
        }
    }

    /// A host function or exported function over handles.
    @FunctionalInterface
    public interface HandleFunction {

        /// Returns a handle made from `handle` and `offset`.
        long apply(long handle, int offset);
    }

    /// The typed raiser of an event of an `i64` and an `i32`.
    @FunctionalInterface
    public interface HandleRaiser {

        /// Raises the event.
        void raise(long handle, int amount);
    }

    /// A snippet of an `i64` result.
    @FunctionalInterface
    public interface HandleSnippet {

        /// Returns the snippet's result.
        long get();
    }
}
