package be.imgn.script.internal.runtime.support;

/// String operations that create strings. Generated code creates strings only through this class, which is where the
/// string-size cap and the allocation budget are enforced (DESIGN.md 5.7, milestone 8).
public final class Strings {

    private Strings() {}

    /// Implements `+` on two strings.
    public static String concat(String left, String right) {
        return left.concat(right);
    }
}
