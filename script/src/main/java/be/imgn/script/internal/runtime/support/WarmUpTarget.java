package be.imgn.script.internal.runtime.support;

import java.util.function.IntUnaryOperator;
import org.jspecify.annotations.Nullable;

/// The Java class the runtime warm-up's engine declares, so that its module runs the generated code of Java calls
/// once before any script does (milestone 3 design 10): a construction, instance and static calls, field reads, the
/// Java primitives behind the conversion forms, a `null` result under a non-null type, and exceptions that trap or
/// that a mapping turns into an `Err` of a `string` or of the declared class [Refusal]. Its nested types [Shape],
/// [Round], [Flat] and [Mode], which the engine declares too, are matched by type and by enum constant, and the
/// record [Spot], which it declares as a struct, is read from Java and passed to it, also as an `Option` through
/// [Sight] (milestone 4 design 8.2, 10.4). Scripts pass it functions as the JDK's `Runnable` and `IntUnaryOperator`
/// (milestone 6 design 5): host functional interfaces must be exported, which its own package is not.
///
/// It is not part of the runtime library generated code calls, and no other engine can declare it: its package is not
/// exported, which the public `declareClass` checks, and only the warm-up's engine skips that check.
///
/// It has no public fields that a script could write: the parent's Checkstyle rules allow public fields only when
/// they are static and final (milestone 3 plan, amendment 59).
public final class WarmUpTarget {

    /// A non-null field of a declared class, which a read checks for `null`.
    public static final String NAME = "target";

    private int count;

    /// The last spot a script gave, if any.
    private @Nullable Spot kept;

    /// The last action a script gave [#keepAction(Runnable)], if any.
    private @Nullable Runnable action;

    /// Creates a target whose counter starts at `count`.
    public WarmUpTarget(int count) {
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

    /// Returns `value` as a Java `long`, for `i32.fromLong` and `i32.wrapLong`.
    public static long widen(int value) {
        return value;
    }

    /// Returns half of `value` as a Java `double`, for `f32.fromDouble`.
    public static double halve(int value) {
        return value / 2.0;
    }

    /// Returns `value`, a Java `short`, for `i32.toShort` and `i32.fromShort`.
    public static short echoShort(short value) {
        return value;
    }

    /// Returns `value`, a Java `byte`, for `i32.toByte` and `i32.fromByte`.
    public static byte echoByte(byte value) {
        return value;
    }

    /// Returns `value`, a Java `char`, for `i32.toChar` and `i32.fromChar`.
    public static char echoChar(char value) {
        return value;
    }

    /// Parses `text` as an integer; the warm-up's engine maps the [NumberFormatException] of a text that is not
    /// one, whose error is then its message, a `string`.
    public int parse(String text) {
        return Integer.parseInt(text);
    }

    /// Returns `code` if it is zero; else throws a [Refusal] with that code, which the warm-up's engine maps to an
    /// `Err` of the declared class, if it is positive, and an [IllegalArgumentException], which still traps, if it
    /// is negative.
    public int refuse(int code) {
        if (code < 0) {
            throw new IllegalArgumentException("a negative code");
        }
        if (code > 0) {
            throw new Refusal(code);
        }
        return code;
    }

    /// Throws an exception that no mapping covers, which traps.
    public void fail() {
        throw new IllegalStateException("the warm-up target's failing method");
    }

    /// Returns `null`, which the warm-up's engine declares non-null, so that the call traps.
    public @Nullable String nothing() {
        return null;
    }

    /// Returns what `operator`, a function a script passes, gives for `value` (milestone 6 design 5.1).
    public static int applyTo(IntUnaryOperator operator, int value) {
        return operator.applyAsInt(value);
    }

    /// Runs `runnable`, a function a script passes, at once.
    public static void runNow(Runnable runnable) {
        runnable.run();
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

    /// Returns the spot `(1, 2)`, a record the warm-up's engine declares as a struct, which a script reads
    /// through its accessors (milestone 4 design 8.2).
    public Spot spot() {
        return new Spot(1, 2);
    }

    /// Returns [#spot()] if `present`, else `null`, so that a script reads both outcomes of the `Option`.
    public @Nullable Spot maybeSpot(boolean present) {
        return present ? spot() : null;
    }

    /// Keeps `spot`, a record a script builds from a struct to pass it (milestone 4 design 8.2).
    public void move(Spot spot) {
        kept = spot;
    }

    /// Returns the last spot a script gave, or `null` if none.
    public @Nullable Spot kept() {
        return kept;
    }

    /// Returns a [Round] for `kind` 0 and a [Flat] otherwise, so that a `match` on the [Shape] takes each path.
    public static Shape shape(int kind) {
        if (kind == 0) {
            return new Round();
        }
        return new Flat();
    }

    /// Returns [Mode#ON] for `index` 0 and [Mode#OFF] otherwise, so that a `match` on the [Mode] takes each path.
    public static Mode mode(int index) {
        if (index == 0) {
            return Mode.ON;
        }
        return Mode.OFF;
    }

    /// A sealed interface whose permitted classes are all declared: a `match` tests [Round] with `instanceof`
    /// and takes [Flat], the last cell, without a test.
    public sealed interface Shape permits Round, Flat {}

    /// A [Shape].
    public static final class Round implements Shape {

        /// Creates a round shape.
        public Round() {}
    }

    /// The other [Shape].
    public static final class Flat implements Shape {

        /// Creates a flat shape.
        public Flat() {}
    }

    /// A declared Java enum, whose constants a `match` compares by identity.
    public enum Mode {
        ON,
        OFF
    }

    /// A record the warm-up's engine declares as the struct `Spot`.
    ///
    /// @param x the first coordinate
    /// @param y the second coordinate
    public record Spot(float x, float y) {}

    /// A class with a nullable record parameter, which the warm-up's engine declares without `nullMarked`: a
    /// parameter's nullness has no option of the declaration, and JSpecify, which the library requires statically
    /// only, may be missing at run time, and its annotations with it. Then its parameter and result are nullable,
    /// as its annotations say where they are present.
    public static final class Sight {

        private Sight() {}

        /// Returns `spot`, which is `null` for a script's `None`, so that a script passes both outcomes of an
        /// `Option` to Java and reads both back.
        public static @Nullable Spot aimed(@Nullable Spot spot) {
            return spot;
        }
    }

    /// The exception of [#refuse(int)], a declared class: the error of a mapped call is cast to it.
    public static final class Refusal extends RuntimeException {

        private static final long serialVersionUID = 1L;

        private final int code;

        /// Creates a refusal with the code `code`.
        public Refusal(int code) {
            super("refused");
            this.code = code;
        }

        /// Returns the code of the refusal.
        public int code() {
            return code;
        }
    }
}
