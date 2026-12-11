package be.imgn.script.internal.runtime.support;

import org.jspecify.annotations.Nullable;

/// String operations that create strings. Generated code creates strings only through this class, which is where
/// the string-size cap and the allocation budget are enforced (`docs/design/05-07-resource-limits.md` 5.7,
/// milestone 8).
public final class Strings {

    private Strings() {}

    /// Implements `+` on two strings.
    public static String concat(String left, String right) {
        return left.concat(right);
    }

    /// Implements `s.substring(start, end)`: the code units from `start` (inclusive) to `end` (exclusive). Traps with
    /// `index out of bounds` unless `0 <= start <= end <= s.length()`.
    public static String substring(String s, int start, int end) {
        if (start < 0 || start > end || end > s.length()) {
            throw Traps.indexOutOfBounds();
        }
        return s.substring(start, end);
    }

    /// Implements `s.contains(t)`. It is here rather than a direct call of [String#contains], whose [CharSequence]
    /// parameter would add a type to the list generated code may use.
    public static boolean contains(String s, String t) {
        return s.contains(t);
    }

    /// Implements `s.trim()`: without leading and trailing characters at or below U+0020.
    public static String trim(String s) {
        return s.trim();
    }

    /// Implements `==` between `string?` values, or a `string?` and a `string` (milestone 3 design 3.3): by
    /// content, and `null` is equal only to `null`.
    public static boolean equalsNullable(@Nullable String left, @Nullable String right) {
        return left == null ? right == null : left.equals(right);
    }

    /// Returns the hash of a `string` or `string?` map key (milestone 5 design 4.4): [String#hashCode()], which the
    /// JDK specifies, or 0 for `null`.
    public static int hashNullable(@Nullable String key) {
        return key == null ? 0 : key.hashCode();
    }

    /// Implements a string interpolation of two texts (design 6.5).
    public static String interpolate(String first, String second) {
        return first.concat(second);
    }

    /// Implements a string interpolation of three texts. Java's `+` would compile to an `invokedynamic`, whose call
    /// site links on its first run, which support classes avoid (design 4).
    public static String interpolate(String first, String second, String third) {
        return first.concat(second).concat(third);
    }

    /// Implements a string interpolation of four texts, like that of three.
    public static String interpolate(String first, String second, String third, String fourth) {
        return first.concat(second).concat(third).concat(fourth);
    }

    /// Implements a string interpolation of five texts or more, joined in a buffer of the exact length.
    public static String interpolate(String[] texts) {
        var length = 0L;
        for (var text : texts) {
            length += text.length();
        }
        var result = new StringBuilder(capacityFor(length));
        for (var text : texts) {
            result.append(text);
        }
        return result.toString();
    }

    /// A result too long for a string fails when it is appended, as `concat` fails, rather than here.
    private static int capacityFor(long length) {
        return (int) Math.min(length, Integer.MAX_VALUE);
    }
}
