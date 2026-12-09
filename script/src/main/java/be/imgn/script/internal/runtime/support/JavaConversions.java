package be.imgn.script.internal.runtime.support;

/// The checked conversions between `i32` and the Java primitives that are not script types (milestone 3 design 4.5,
/// 7.6): `i32.fromLong` takes a Java `long` result, and `i32.toShort`, `i32.toByte` and `i32.toChar` give a Java
/// argument. Each traps with `conversion out of range` unless the value fits; the conversions that cannot fail are
/// JVM instructions, emitted inline. The JIT inlines these.
public final class JavaConversions {

    private JavaConversions() {}

    /// Returns `value` as an `i32`.
    ///
    /// @throws be.imgn.script.ScriptTrap of kind `conversion out of range` unless `i32.min <= value <= i32.max`
    public static int fromLong(long value) {
        if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
            throw Traps.conversionOutOfRange();
        }
        return (int) value;
    }

    /// Returns `value` as a Java `short`.
    ///
    /// @throws be.imgn.script.ScriptTrap of kind `conversion out of range` unless `-32768 <= value <= 32767`
    public static short toShort(int value) {
        if (value < Short.MIN_VALUE || value > Short.MAX_VALUE) {
            throw Traps.conversionOutOfRange();
        }
        return (short) value;
    }

    /// Returns `value` as a Java `byte`.
    ///
    /// @throws be.imgn.script.ScriptTrap of kind `conversion out of range` unless `-128 <= value <= 127`
    public static byte toByte(int value) {
        if (value < Byte.MIN_VALUE || value > Byte.MAX_VALUE) {
            throw Traps.conversionOutOfRange();
        }
        return (byte) value;
    }

    /// Returns `value` as a Java `char`, the UTF-16 code unit of that number.
    ///
    /// @throws be.imgn.script.ScriptTrap of kind `conversion out of range` unless `0 <= value <= 65535`
    public static char toChar(int value) {
        if (value < Character.MIN_VALUE || value > Character.MAX_VALUE) {
            throw Traps.conversionOutOfRange();
        }
        return (char) value;
    }
}
