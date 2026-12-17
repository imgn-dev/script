package be.imgn.script.testsuite.fixtures;

import be.imgn.script.testsuite.ScriptField;

/// Methods and fields of the Java primitive types that are not script types, `double`, `short`, `byte` and `char`, in
/// both directions (milestone 3 design 4.5): results that scripts convert with the result forms, and parameters and
/// fields that take the implicit widenings and the argument forms. Its `long` members are `i64` ones, which take an
/// `i64` as is and the widenings of a `short`, `byte` or `char`. The `show` methods return what
/// Java received, so that a script prints it.
public final class JavaNumbers {

    /// A static `long`, which scripts assign through the class. Each test file sets it before reading it, since
    /// every file shares the class.
    @ScriptField
    public static long ticks;

    /// A `long` field, 0 at first.
    @ScriptField
    public long total;

    /// A `double` field, 0 at first.
    @ScriptField
    public double ratio;

    /// A `short` field, 0 at first.
    @ScriptField
    public short small;

    /// A `byte` field, 0 at first.
    @ScriptField
    public byte tiny;

    /// A `char` field, `'A'` at first.
    @ScriptField
    public char letter = 'A';

    /// A `float` field, 0 at first, which an `i32` cannot widen to.
    @ScriptField
    public float scale;

    /// Returns the sum of two `long` values, which may lie outside the range of `i32`.
    public static long sum(long first, long second) {
        return first + second;
    }

    /// Returns `dividend / divisor`, computed in `double`.
    public static double quotient(double dividend, double divisor) {
        return dividend / divisor;
    }

    /// Returns `value` unchanged.
    public static short echoShort(short value) {
        return value;
    }

    /// Returns `value` unchanged.
    public static byte echoByte(byte value) {
        return value;
    }

    /// Returns `value` unchanged.
    public static char echoChar(char value) {
        return value;
    }

    /// Returns `long ` followed by the value Java received.
    public static String showLong(long value) {
        return "long " + value;
    }

    /// Returns `double ` followed by the value Java received.
    public static String showDouble(double value) {
        return "double " + value;
    }

    /// Returns `float ` followed by the value Java received.
    public static String showFloat(float value) {
        return "float " + value;
    }

    /// Returns `int ` followed by the value Java received.
    public static String showInt(int value) {
        return "int " + value;
    }

    /// Returns `short ` followed by the value Java received.
    public static String showShort(short value) {
        return "short " + value;
    }

    /// Returns `byte ` followed by the value Java received.
    public static String showByte(byte value) {
        return "byte " + value;
    }

    /// Returns `char ` followed by the number of the UTF-16 code unit Java received.
    public static String showChar(char value) {
        return "char " + (int) value;
    }

    /// Returns what the fields hold: `total ratio small tiny letter scale`, the `char` as its number.
    public String fields() {
        return total + " " + ratio + " " + small + " " + tiny + " " + (int) letter + " " + scale;
    }

    /// Returns the total plus `amount`, as an instance method.
    public long totalPlus(long amount) {
        return total + amount;
    }
}
