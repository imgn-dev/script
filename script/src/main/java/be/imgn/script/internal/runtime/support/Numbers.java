package be.imgn.script.internal.runtime.support;

/// `i32.parse`, `i64.parse` and `f32.parse` (milestone 4 design 3.6), which return an `Option`. Each takes the VM's
/// return registers first and returns its result as a script function returns a compound value (design 7.4): the tag
/// as its JVM result, `0` for `Some` and `1` for `None`, and the value in the register of its kind, `int`, `long` or
/// `float` register 0, zero for `None`.
///
/// All accept ASCII digits only: Java's parsers accept every Unicode decimal digit, a set that grows with the
/// Unicode version of the running Java release, so the same text could parse on one machine and not on another.
public final class Numbers {

    /// The tag of `Some`.
    private static final int SOME_TAG = 0;

    /// The tag of `None`.
    private static final int NONE_TAG = 1;

    private static final int RADIX = 10;

    /// What [#digitsValue(String, int)] returns for a text that is not a run of digits.
    private static final long NOT_DIGITS = -1;

    /// A bound above the magnitude of every `i32`, at which [#digitsValue(String, int)] stops growing, so that it
    /// never overflows a `long`.
    private static final long MAGNITUDE_CAP = 1L << Integer.SIZE;

    private Numbers() {}

    /// Implements `i32.parse(text)`: an optional `-`, then one or more ASCII digits and nothing else, within the
    /// range of `i32`; leading zeros are allowed.
    public static int parseI32(ReturnRegisters registers, String text) {
        var negative = text.startsWith("-");
        var magnitude = digitsValue(text, negative ? 1 : 0);
        var largest = negative ? -(long) Integer.MIN_VALUE : Integer.MAX_VALUE;
        if (magnitude == NOT_DIGITS || magnitude > largest) {
            registers.setInt(0, 0);
            return NONE_TAG;
        }
        var value = negative ? -magnitude : magnitude;
        registers.setInt(0, (int) value);
        return SOME_TAG;
    }

    /// Implements `i64.parse(text)`: an optional `-`, then one or more ASCII digits and nothing else, within the
    /// range of `i64`; leading zeros are allowed.
    public static int parseI64(ReturnRegisters registers, String text) {
        var negative = text.startsWith("-");
        var start = negative ? 1 : 0;
        if (start == text.length() || digitsEnd(text, start) != text.length()) {
            registers.setLong(0, 0);
            return NONE_TAG;
        }
        // Accumulated negatively, so that i64.min, whose magnitude no long holds, needs no special case.
        var value = 0L;
        for (var index = start; index < text.length(); index++) {
            var digit = text.charAt(index) - '0';
            if (value < (Long.MIN_VALUE + digit) / RADIX) {
                registers.setLong(0, 0);
                return NONE_TAG;
            }
            value = value * RADIX - digit;
        }
        if (!negative && value == Long.MIN_VALUE) {
            registers.setLong(0, 0);
            return NONE_TAG;
        }
        registers.setLong(0, negative ? value : -value);
        return SOME_TAG;
    }

    /// Implements `f32.parse(text)`: an optional `-`, digits, optionally `.` and digits, optionally `e` or `E`, an
    /// optional sign and digits, all ASCII; or exactly `NaN`, `Infinity` or `-Infinity`. The value is the `f32`
    /// nearest to the decimal, ties to even, which [Float#parseFloat(String)] computes once the text is known to
    /// follow this grammar, a subset of the one it accepts.
    public static int parseF32(ReturnRegisters registers, String text) {
        if (!isSpecialValue(text) && !isDecimal(text)) {
            registers.setFloat(0, 0);
            return NONE_TAG;
        }
        registers.setFloat(0, Float.parseFloat(text));
        return SOME_TAG;
    }

    private static boolean isSpecialValue(String text) {
        return "NaN".equals(text) || "Infinity".equals(text) || "-Infinity".equals(text);
    }

    /// Returns the value of the ASCII digits of `text` from `start` to its end, capped at [#MAGNITUDE_CAP], or
    /// [#NOT_DIGITS] if there are none or another character follows.
    private static long digitsValue(String text, int start) {
        if (digitsEnd(text, start) != text.length() || start == text.length()) {
            return NOT_DIGITS;
        }
        var value = 0L;
        for (var index = start; index < text.length(); index++) {
            value = Math.min(value * RADIX + (text.charAt(index) - '0'), MAGNITUDE_CAP);
        }
        return value;
    }

    /// Returns whether `text` is `-`? digits [`.` digits] [(`e`|`E`) [`+`|`-`] digits], all digits ASCII.
    private static boolean isDecimal(String text) {
        var integerStart = text.startsWith("-") ? 1 : 0;
        var integerEnd = digitsEnd(text, integerStart);
        if (integerEnd == integerStart) {
            return false;
        }
        var end = exponentEnd(text, fractionEnd(text, integerEnd));
        return end == text.length();
    }

    /// Returns where the fraction that may start at `start`, a `.` and digits, ends: `start` itself if there is no
    /// `.` there, or `-1` if the `.` is not followed by a digit.
    private static int fractionEnd(String text, int start) {
        if (start == text.length() || text.charAt(start) != '.') {
            return start;
        }
        var digitsStart = start + 1;
        var end = digitsEnd(text, digitsStart);
        return end == digitsStart ? -1 : end;
    }

    /// Returns where the exponent that may start at `start`, an `e` or `E`, an optional sign and digits, ends:
    /// `start` itself if there is no exponent mark there, or `-1` if `start` is, or if the mark and its sign are
    /// not followed by a digit.
    private static int exponentEnd(String text, int start) {
        if (start < 0 || start == text.length() || !isExponentMark(text.charAt(start))) {
            return start;
        }
        var digitsStart = start + 1;
        if (digitsStart < text.length() && isSign(text.charAt(digitsStart))) {
            digitsStart++;
        }
        var end = digitsEnd(text, digitsStart);
        return end == digitsStart ? -1 : end;
    }

    private static boolean isExponentMark(char character) {
        return character == 'e' || character == 'E';
    }

    private static boolean isSign(char character) {
        return character == '+' || character == '-';
    }

    /// Returns the end of the run of ASCII digits of `text` that starts at `start`: `start` itself if there is
    /// none.
    private static int digitsEnd(String text, int start) {
        var end = start;
        while (end < text.length() && isAsciiDigit(text.charAt(end))) {
            end++;
        }
        return end;
    }

    private static boolean isAsciiDigit(char character) {
        return character >= '0' && character <= '9';
    }

    /// The metered entry point of [#parseI32(ReturnRegisters, String)] (milestone 8 design 4.3): charges the text's
    /// length before parsing it.
    public static int parseI32Metered(ReturnRegisters registers, String text, Meter meter) {
        meter.chargeWork(text.length());
        return parseI32(registers, text);
    }

    /// The metered entry point of [#parseI64(ReturnRegisters, String)]: charges the text's length before parsing
    /// it.
    public static int parseI64Metered(ReturnRegisters registers, String text, Meter meter) {
        meter.chargeWork(text.length());
        return parseI64(registers, text);
    }

    /// The metered entry point of [#parseF32(ReturnRegisters, String)]: charges the text's length before parsing
    /// it, and the bytes of the JDK's copies of the text while it parses it, as for a string built (milestone 8
    /// design AL2).
    public static int parseF32Metered(ReturnRegisters registers, String text, Meter meter) {
        meter.chargeWork(text.length());
        meter.allocate(Meter.builtStringAllocation(text.length()));
        return parseF32(registers, text);
    }
}
