package be.imgn.script.internal.runtime;

import be.imgn.script.testsuite.ScriptField;
import org.jspecify.annotations.Nullable;

/// A class [ClassInitialisationProbe]'s engine declares, for the Java calls its module makes deep in a
/// recursion: construction, instance and static methods, instance and static fields read and written, the Java
/// primitives behind the conversion forms, a `null` result under a non-null type, and exceptions that trap or that a
/// mapping turns into an `Err` of a `string` or of the declared class [Refusal]; records of [ProbeSpot], which the
/// probe's engine declares as a struct, read and passed, nullable ones too; and its nested types [Figure], [Round],
/// [Flat] and [Mode], which the probe's engine declares too, for matches by type and by enum constant; and
/// functions passed as its host functional interfaces [Check] and [Shift] and as a `Runnable` (milestone 6 design 5).
/// Every exception it throws, and every object it returns, is of a class initialised before the probe's check
/// starts: by the warm-up, or by the engine's `build()`, which initialises the declared classes.
public final class ProbeGadget {

    /// A static field, read and written.
    @ScriptField
    public static int total;

    /// An instance field, read and written.
    @ScriptField
    public int count;

    /// A non-null field of a reference type, whose read checks the value for `null`.
    @ScriptField
    public String label = "gadget";

    private @Nullable Runnable action;

    /// Creates a gadget whose counter starts at `count`.
    public ProbeGadget(int count) {
        this.count = count;
    }

    /// Increments the counter, then returns it.
    public int next() {
        count++;
        return count;
    }

    /// Returns `value` doubled.
    public static int twice(int value) {
        return value * 2;
    }

    /// Returns `value` as a Java `long`.
    public static long widen(int value) {
        return value;
    }

    /// Returns `value` plus one as a Java `long`, which can be beyond the range of `i32`.
    public static long successor(int value) {
        return value + 1L;
    }

    /// Returns half of `value` as a Java `double`.
    public static double halve(int value) {
        return value / 2.0;
    }

    public static short echoShort(short value) {
        return value;
    }

    public static byte echoByte(byte value) {
        return value;
    }

    public static char echoChar(char value) {
        return value;
    }

    /// Parses `text` as an integer: the probe's engine maps the [NumberFormatException] of a text that is not one.
    public int parse(String text) {
        return Integer.parseInt(text);
    }

    /// Returns `code` if it is zero; else throws a [Refusal], which the probe's engine maps, if it is positive, and
    /// an [IllegalArgumentException], which it does not map, if it is negative.
    public int refuse(int code) {
        if (code < 0) {
            throw new IllegalArgumentException("a negative code");
        }
        if (code > 0) {
            throw new Refusal(code);
        }
        return code;
    }

    /// Throws an exception that no mapping covers.
    public void fail() {
        throw new IllegalStateException("the probe gadget's failing method");
    }

    /// Returns `null`, which the probe's engine declares non-null.
    public @Nullable String nothing() {
        return null;
    }

    /// Returns the spot `(1, 2)`.
    public ProbeSpot spot() {
        return new ProbeSpot(1, 2);
    }

    /// Returns the spot `(3, 4)` if `present`, else `null`.
    public @Nullable ProbeSpot maybeSpot(boolean present) {
        return present ? new ProbeSpot(3, 4) : null;
    }

    /// Returns the `x` of `spot`, a record a script builds from a struct.
    public float move(ProbeSpot spot) {
        return spot.x();
    }

    /// Returns the `y` of `spot`, or `-1` for `null`, a script's `None`.
    public float aim(@Nullable ProbeSpot spot) {
        return spot == null ? -1 : spot.y();
    }

    /// Returns what `check`, a function a script passes, says of `value` (milestone 6 design 5.1).
    public static boolean test(Check check, int value) {
        return check.accept(value);
    }

    /// Returns what `shift`, a function a script passes, gives for the spot `(1, 2)`: records cross both ways.
    public static ProbeSpot shifted(Shift shift) {
        return shift.apply(new ProbeSpot(1, 2));
    }

    /// Keeps `runnable`, a function a script passes, which [#runAction()] runs later.
    public void keepAction(Runnable runnable) {
        action = runnable;
    }

    /// Runs the action [#keepAction(Runnable)] kept, if any.
    public void runAction() {
        var kept = action;
        if (kept != null) {
            kept.run();
        }
    }

    /// Returns a [Round] for `kind` 0 and a [Flat] otherwise.
    public static Figure figure(int kind) {
        if (kind == 0) {
            return new Round();
        }
        return new Flat();
    }

    /// Returns [Mode#ON] for `index` 0 and [Mode#OFF] otherwise.
    public static Mode mode(int index) {
        if (index == 0) {
            return Mode.ON;
        }
        return Mode.OFF;
    }

    /// A sealed interface whose permitted classes are all declared.
    /// A host functional interface the probe's engine declares, which maps to `fn(i32) -> bool`.
    @FunctionalInterface
    public interface Check {

        /// Returns whether `value` passes.
        boolean accept(int value);
    }

    /// A host functional interface the probe's engine declares, which maps to `fn(ProbeSpot) -> ProbeSpot`.
    @FunctionalInterface
    public interface Shift {

        /// Returns `spot` moved.
        ProbeSpot apply(ProbeSpot spot);
    }

    public sealed interface Figure permits Round, Flat {}

    /// A [Figure].
    public static final class Round implements Figure {}

    /// The other [Figure].
    public static final class Flat implements Figure {}

    /// A declared Java enum.
    public enum Mode {
        ON,
        OFF
    }

    /// The exception of [#refuse(int)], a declared class.
    public static final class Refusal extends RuntimeException {

        private static final long serialVersionUID = 1L;

        private final int code;

        public Refusal(int code) {
            super("refused");
            this.code = code;
        }

        public int code() {
            return code;
        }
    }
}
