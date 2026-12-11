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

    private TextForms() {}

    public static String of(int value) {
        return Integer.toString(value);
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
        var text = new StringBuilder(value.length() + 2);
        text.append('"');
        for (var index = 0; index < value.length(); index++) {
            appendEscaped(text, value.charAt(index));
        }
        return text.append('"').toString();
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
        var text = new StringBuilder();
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
        if (keys.length == 0) {
            return "[:]";
        }
        var text = new StringBuilder();
        text.append('[');
        for (var index = 0; index < keys.length; index++) {
            if (index > 0) {
                text.append(SEPARATOR);
            }
            text.append(keys[index]).append(KEY_SEPARATOR).append(values[index]);
        }
        return text.append(']').toString();
    }
}
