package be.imgn.script.internal.runtime.support;

import org.jspecify.annotations.Nullable;

/// The canonical text forms of values (`docs/language/06-expressions.md` 6.10), used by `print`, `string(...)` and
/// interpolation. Each is exactly specified by the JDK or here, so the text is the same on every machine. The text
/// helpers of collections (milestone 5 design 1.6, 5.3) build their element texts with these and join them with
/// [#list(String[])] or [#map(String[], String[])].
public final class TextForms {

    /// The code point below which every character but the named escapes is written as a code escape: `u{X}`
    /// after a backslash.
    private static final int FIRST_PRINTABLE = 0x20;

    /// `DEL`, written as a code escape.
    private static final int DELETE = 0x7F;

    /// The digits of a code escape, which writes at most two of them here.
    private static final String HEXADECIMAL_DIGITS = "0123456789ABCDEF";

    /// The bits of one hexadecimal digit.
    private static final int DIGIT_BITS = 4;

    private static final int DIGIT_MASK = 0xF;

    /// The text of a `null` element of a `string?` collection.
    private static final String NULL_TEXT = "null";

    private static final String SEPARATOR = ", ";

    private static final String KEY_SEPARATOR = ": ";

    /// The capacity of a [StringBuilder] made without one.
    private static final int DEFAULT_CAPACITY = 16;

    /// The length of a code escape with one digit: a backslash, `u{`, the digit and `}`.
    private static final int SHORT_CODE_ESCAPE = 5;

    /// The length of the longest text of an `i32`, `-2147483648`.
    private static final int LONGEST_INT_TEXT = 11;

    /// The length of the longest text of an `i64`, `-9223372036854775808`.
    private static final int LONGEST_LONG_TEXT = 20;

    /// The length of the longest text of an `f32`, such as `-1.17549435E-38`.
    private static final int LONGEST_FLOAT_TEXT = 15;

    private TextForms() {}

    public static String of(int value) {
        return Integer.toString(value);
    }

    /// Returns the text of an `i64`: decimal, with a leading `-` for a negative value.
    public static String of(long value) {
        return Long.toString(value);
    }

    /// Returns the shortest decimal that rounds to `value`, as [Float#toString(float)] specifies it.
    public static String of(float value) {
        return Float.toString(value);
    }

    public static String of(boolean value) {
        return Boolean.toString(value);
    }

    /// Returns `value` as a string literal writes it (milestone 5 design 1.6): in double quotes, with `\\`, `\"`,
    /// `\$`, `\n`, `\r`, `\t` and `\0` escaped, and a code escape (`u{X}` after a backslash) for every other
    /// code point below `U+0020` and for `U+007F`; `null`, unquoted, for `null`.
    public static String quoted(@Nullable String value) {
        if (value == null) {
            return NULL_TEXT;
        }
        return quoted(value, value.length() + 2);
    }

    /// Returns the text of `value` in double quotes, escaped, built in a buffer of `capacity` units first.
    private static String quoted(String value, int capacity) {
        var text = new StringBuilder(capacity);
        text.append('"');
        for (var index = 0; index < value.length(); index++) {
            appendEscaped(text, value.charAt(index));
        }
        return text.append('"').toString();
    }

    /// Appends to `text` as much of the text [#quoted(String)] writes of `value` as `room` characters hold, and
    /// returns whether it all fit, its closing quote included: what a text cut to a size shows of a string
    /// (milestone 9 design 2.2). It stops before an escape or a surrogate pair that does not fit whole, and
    /// reads no more of `value` than fits, however long it is.
    public static boolean appendQuoted(StringBuilder text, String value, int room) {
        var limit = text.length() + room;
        var fits = room > 0;
        if (fits) {
            text.append('"');
        }
        var index = 0;
        while (fits && index < value.length()) {
            var start = text.length();
            var units = isSurrogatePairAt(value, index) ? 2 : 1;
            if (units == 2) {
                text.append(value, index, index + 2);
            } else {
                appendEscaped(text, value.charAt(index));
            }
            index += units;
            fits = text.length() <= limit;
            if (!fits) {
                text.setLength(start);
            }
        }
        fits = fits && text.length() < limit;
        if (fits) {
            text.append('"');
        }
        return fits;
    }

    /// Returns whether a surrogate pair starts at `index` of `value`.
    private static boolean isSurrogatePairAt(String value, int index) {
        return Character.isHighSurrogate(value.charAt(index))
                && index + 1 < value.length()
                && Character.isLowSurrogate(value.charAt(index + 1));
    }

    /// Appends `character` to `text`, escaped as a string literal needs it. A code unit of a surrogate pair is
    /// above `U+007F`, so it is appended unchanged, as its pair's other half is.
    private static void appendEscaped(StringBuilder text, char character) {
        var escape = escapeOf(character);
        if (escape != 0) {
            text.append('\\').append(escape);
        } else if (character < FIRST_PRINTABLE || character == DELETE) {
            appendCodeEscape(text, character);
        } else {
            text.append(character);
        }
    }

    /// Appends the code escape of `character`, a code point below `U+0080`: one or two uppercase hexadecimal digits.
    private static void appendCodeEscape(StringBuilder text, char character) {
        text.append("\\u{");
        var high = character >> DIGIT_BITS;
        if (high != 0) {
            text.append(HEXADECIMAL_DIGITS.charAt(high));
        }
        text.append(HEXADECIMAL_DIGITS.charAt(character & DIGIT_MASK)).append('}');
    }

    /// Returns the letter of the named escape of `character`, or `0` when it has none.
    private static char escapeOf(char character) {
        return switch (character) {
            case '\\' -> '\\';
            case '"' -> '"';
            case '$' -> '$';
            case '\n' -> 'n';
            case '\r' -> 'r';
            case '\t' -> 't';
            case '\0' -> '0';
            default -> 0;
        };
    }

    /// Returns the text form of an array or a list whose elements have the texts `elements`: `[1, 2, 3]`, `[]`.
    public static String list(String[] elements) {
        return list(elements, DEFAULT_CAPACITY);
    }

    /// Returns the text form of a list whose elements have the texts `elements`, built in a buffer of `capacity`
    /// units first.
    private static String list(String[] elements, int capacity) {
        var text = new StringBuilder(capacity);
        text.append('[');
        for (var index = 0; index < elements.length; index++) {
            if (index > 0) {
                text.append(SEPARATOR);
            }
            text.append(elements[index]);
        }
        return text.append(']').toString();
    }

    /// Returns the text form of a map whose entries, in insertion order, have the key texts `keys` and the value
    /// texts `values`, of the same length: `["sword": 10, "shield": 5]`, `[:]`.
    public static String map(String[] keys, String[] values) {
        return map(keys, values, DEFAULT_CAPACITY);
    }

    /// Returns the text form of a map whose entries have the key texts `keys` and the value texts `values`, built in
    /// a buffer of `capacity` units first.
    private static String map(String[] keys, String[] values, int capacity) {
        if (keys.length == 0) {
            return "[:]";
        }
        var text = new StringBuilder(capacity);
        text.append('[');
        for (var index = 0; index < keys.length; index++) {
            if (index > 0) {
                text.append(SEPARATOR);
            }
            text.append(keys[index]).append(KEY_SEPARATOR).append(values[index]);
        }
        return text.append(']').toString();
    }

    /// The metered entry point of [#of(int)] (milestone 8 design AL2, AL7): charges the bytes of the longest text
    /// of an `i32` before building it, then checks its length against the longest string. An `i32`'s text is too
    /// short to measure first: the check comes before the text reaches any state.
    public static String ofMetered(int value, Meter meter) {
        meter.allocate(Meter.stringAllocation(LONGEST_INT_TEXT));
        var text = Integer.toString(value);
        meter.checkStringLength(text.length());
        return text;
    }

    /// The metered entry point of [#of(long)], as [#ofMetered(int, Meter)] is that of [#of(int)].
    public static String ofMetered(long value, Meter meter) {
        meter.allocate(Meter.stringAllocation(LONGEST_LONG_TEXT));
        var text = Long.toString(value);
        meter.checkStringLength(text.length());
        return text;
    }

    /// The metered entry point of [#of(float)]: charges the bytes of the longest text of an `f32` and of the JDK's
    /// buffer for it, then checks its length, as [#ofMetered(int, Meter)] does.
    public static String ofMetered(float value, Meter meter) {
        meter.allocate(Meter.builtStringAllocation(LONGEST_FLOAT_TEXT));
        var text = Float.toString(value);
        meter.checkStringLength(text.length());
        return text;
    }

    /// The metered entry point of [#quoted(String)] (milestone 8 design 4.3, AL2, AL7): charges the value's length
    /// and its quotes, which the escapes' scan reads, checks the length of the text, then charges its bytes, before
    /// building it in a buffer of its exact length.
    public static String quotedMetered(@Nullable String value, Meter meter) {
        meter.chargeWork(value == null ? NULL_TEXT.length() : value.length() + 2L);
        if (value == null) {
            return NULL_TEXT;
        }
        var length = quotedLength(value);
        meter.checkStringLength(length);
        meter.allocate(Meter.builtStringAllocation(length));
        return quoted(value, (int) length);
    }

    /// Returns the length of the text [#quoted(String)] makes of `value`.
    private static long quotedLength(String value) {
        var length = 2L;
        for (var index = 0; index < value.length(); index++) {
            var character = value.charAt(index);
            if (escapeOf(character) != 0) {
                length += 2;
            } else if (character < FIRST_PRINTABLE || character == DELETE) {
                length += character >> DIGIT_BITS == 0 ? SHORT_CODE_ESCAPE : SHORT_CODE_ESCAPE + 1;
            } else {
                length++;
            }
        }
        return length;
    }

    /// The metered entry point of [#list(String[])]: checks the result's length, then charges it, its bytes and
    /// those of the array of texts generated code made for the call, before building it in a buffer of its exact
    /// length.
    public static String listMetered(String[] elements, Meter meter) {
        var length = Strings.lengthOf(elements) + (long) SEPARATOR.length() * elements.length + 2;
        meter.chargeBuiltString(length, length);
        meter.allocate(Meter.referenceArrayAllocation(elements.length));
        return list(elements, (int) length);
    }

    /// The metered entry point of [#map(String[], String[])]: charges as [#listMetered(String[], Meter)] does, for
    /// both arrays.
    public static String mapMetered(String[] keys, String[] values, Meter meter) {
        var separators = (long) (SEPARATOR.length() + KEY_SEPARATOR.length()) * keys.length;
        var length = Strings.lengthOf(keys) + Strings.lengthOf(values) + separators + 2;
        meter.chargeBuiltString(length, length);
        meter.allocate(Meter.referenceArrayAllocation(keys.length) + Meter.referenceArrayAllocation(values.length));
        return map(keys, values, (int) length);
    }
}
