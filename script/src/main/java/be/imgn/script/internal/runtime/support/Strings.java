package be.imgn.script.internal.runtime.support;

import org.jspecify.annotations.Nullable;

/// String operations that create strings. Generated code creates strings only through this class and [TextForms],
/// which is where the longest string and the allocation budget are enforced (`docs/design/05-07-resource-limits.md`
/// 5.7, milestone 8 design AL2, AL7).
///
/// Each operation whose work grows with its strings has a metered entry point, which takes the VM's meter last
/// and, before it starts, checks the length of the string it creates, then charges its work and its bytes
/// (milestone 8 design 4.3): a metered compile calls it in place of the unmetered one, or of the [String] method
/// it stands for (`CompilerRuntime.meteredTwin`).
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
        var result = new StringBuilder(capacityFor(lengthOf(texts)));
        for (var text : texts) {
            result.append(text);
        }
        return result.toString();
    }

    /// A result too long for a string fails when it is appended, as `concat` fails, rather than here.
    private static int capacityFor(long length) {
        return (int) Math.min(length, Integer.MAX_VALUE);
    }

    /// The metered entry point of [#concat(String, String)]: checks the result's length against the longest
    /// string, then charges its length and its bytes (milestone 8 design AL2, AL7).
    public static String concatMetered(String left, String right, Meter meter) {
        var length = (long) left.length() + right.length();
        meter.chargeString(length, length);
        return left.concat(right);
    }

    /// The metered entry point of [#substring(String, int, int)]: once the bounds are checked, checks the result's
    /// length and charges it and its bytes.
    public static String substringMetered(String s, int start, int end, Meter meter) {
        if (start < 0 || start > end || end > s.length()) {
            throw Traps.indexOutOfBounds();
        }
        meter.chargeString(end - start, end - start);
        return s.substring(start, end);
    }

    /// The metered entry point of [#contains(String, String)]: charges the worst case of the JDK's search.
    public static boolean containsMetered(String s, String t, Meter meter) {
        meter.chargeWork(searchUnits(s, t));
        return s.contains(t);
    }

    /// The metered entry point of `s.indexOf(t)`: charges the worst case of the JDK's search.
    public static int indexOfMetered(String s, String t, Meter meter) {
        meter.chargeWork(searchUnits(s, t));
        return s.indexOf(t);
    }

    /// Returns the units of the worst case of a search for `t` in `s`, `(n - m + 1) × m` (design 4.3), 0 when `t`
    /// is longer.
    private static long searchUnits(String s, String t) {
        var starts = (long) s.length() - t.length() + 1;
        return starts > 0 ? starts * t.length() : 0;
    }

    /// The metered entry point of [#trim(String)]: charges the operand's length, which finding the result's bounds
    /// scans, and the bytes of a result as long, since it is no longer than a string that exists.
    public static String trimMetered(String s, Meter meter) {
        meter.chargeWork(s.length());
        meter.allocate(Meter.stringAllocation(s.length()));
        return s.trim();
    }

    /// The metered entry point of `s.startsWith(t)`: charges the shorter length.
    public static boolean startsWithMetered(String s, String t, Meter meter) {
        meter.chargeWork(Math.min(s.length(), t.length()));
        return s.startsWith(t);
    }

    /// The metered entry point of `s.endsWith(t)`: charges the shorter length.
    public static boolean endsWithMetered(String s, String t, Meter meter) {
        meter.chargeWork(Math.min(s.length(), t.length()));
        return s.endsWith(t);
    }

    /// The metered entry point of `left.equals(right)`, `==` between strings: charges the shorter length.
    public static boolean equalsMetered(String left, @Nullable Object right, Meter meter) {
        meter.chargeWork(right instanceof String text ? Math.min(left.length(), text.length()) : 0);
        return left.equals(right);
    }

    /// The metered entry point of [#equalsNullable(String, String)]: charges the shorter length.
    public static boolean equalsNullableMetered(@Nullable String left, @Nullable String right, Meter meter) {
        meter.chargeWork(left == null || right == null ? 0 : Math.min(left.length(), right.length()));
        return equalsNullable(left, right);
    }

    /// The metered entry point of `left.compareTo(right)`, the ordering of strings: charges the shorter length.
    public static int compareToMetered(String left, String right, Meter meter) {
        meter.chargeWork(Math.min(left.length(), right.length()));
        return left.compareTo(right);
    }

    /// The metered entry point of [#interpolate(String, String)]: checks the result's length, then charges it and
    /// its bytes.
    public static String interpolateMetered(String first, String second, Meter meter) {
        var length = (long) first.length() + second.length();
        meter.chargeString(length, length);
        return first.concat(second);
    }

    /// The metered entry point of [#interpolate(String, String, String)]: checks the result's length, then charges
    /// it and the bytes of the result and of the first two texts' concatenation.
    public static String interpolateMetered(String first, String second, String third, Meter meter) {
        var firstTwo = (long) first.length() + second.length();
        var length = firstTwo + third.length();
        meter.chargeString(length, length);
        meter.allocate(Meter.stringAllocation(firstTwo));
        return interpolate(first, second, third);
    }

    /// The metered entry point of [#interpolate(String, String, String, String)]: checks the result's length, then
    /// charges it and the bytes of the result and of the two concatenations before it.
    public static String interpolateMetered(String first, String second, String third, String fourth, Meter meter) {
        var firstTwo = (long) first.length() + second.length();
        var firstThree = firstTwo + third.length();
        var length = firstThree + fourth.length();
        meter.chargeString(length, length);
        meter.allocate(Meter.stringAllocation(firstTwo) + Meter.stringAllocation(firstThree));
        return interpolate(first, second, third, fourth);
    }

    /// The metered entry point of [#interpolate(String[])]: checks the result's length, then charges it, the
    /// builder's bytes and those of the array of texts generated code made for the call.
    public static String interpolateMetered(String[] texts, Meter meter) {
        var length = lengthOf(texts);
        meter.chargeBuiltString(length, length);
        meter.allocate(Meter.referenceArrayAllocation(texts.length));
        return interpolate(texts);
    }

    /// Returns the sum of the lengths of `texts`.
    static long lengthOf(String[] texts) {
        var length = 0L;
        for (var text : texts) {
            length += text.length();
        }
        return length;
    }
}
