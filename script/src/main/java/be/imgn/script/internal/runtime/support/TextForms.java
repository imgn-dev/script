package be.imgn.script.internal.runtime.support;

/// The canonical text forms of values (`docs/language/06-expressions.md` 6.10), used by `print`. Each is exactly
/// specified by the JDK, so the text is the same on every machine.
public final class TextForms {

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
}
