package be.imgn.script.internal.runtime.support;

/// The identity rule on `f32` values (`docs/language/06-expressions.md` 6.3), which the literal patterns `0.0` and
/// `-0.0` follow (milestone 4 design 4.7). It lives here so that generated code needs no member of [Float] on the
/// allowlist.
public final class Floats {

    private Floats() {}

    /// Returns whether `a` and `b` are the same value: every NaN is identical to every NaN, and `0.0` is not
    /// identical to `-0.0`, unlike IEEE equality.
    public static boolean identical(float a, float b) {
        return Float.floatToIntBits(a) == Float.floatToIntBits(b);
    }

    /// Returns the bits an `f32` map key hashes as (milestone 5 design 4.4): one pattern for every NaN, and distinct
    /// ones for `0.0` and `-0.0`, as the identity rule of [#identical(float, float)] compares keys.
    public static int keyBits(float key) {
        return Float.floatToIntBits(key);
    }
}
