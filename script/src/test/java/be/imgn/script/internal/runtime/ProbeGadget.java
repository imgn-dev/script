package be.imgn.script.internal.runtime;

import be.imgn.script.testsuite.ScriptField;
import org.jspecify.annotations.Nullable;

/// A class [ClassInitialisationProbe]'s engine declares, for the Java calls its module makes deep in a
/// recursion: construction, instance and static methods, instance and static fields read and written, the Java
/// primitives behind the conversion forms, a `null` result under a non-null type, and exceptions that trap or that a
/// mapping turns into an `Err` of a `string` or of the declared class [Refusal]. Every exception it throws is of a
/// class initialised before the probe's check starts: by the warm-up, or by the engine's `build()`.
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
