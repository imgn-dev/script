package be.imgn.script.internal.syntax;

/// The class file's modified UTF-8 encoding of strings, in which string constants are stored with a 16-bit length:
/// the lexer, the constant folder and the module size check measure strings with it.
public final class ModifiedUtf8 {

    /// The longest string constant a class file can hold, in modified UTF-8 bytes.
    public static final int MAXIMUM_CONSTANT_BYTES = 65_535;

    private static final char ONE_BYTE_MINIMUM = '\u0001';
    private static final char ONE_BYTE_MAXIMUM = '\u007F';
    private static final char TWO_BYTE_MAXIMUM = '߿';
    private static final int THREE_BYTES = 3;

    private ModifiedUtf8() {}

    /// Returns the length of `text` in modified UTF-8: one byte for U+0001 to U+007F, two for U+0000 and up to U+07FF,
    /// three for every other UTF-16 code unit (a surrogate pair takes six).
    public static long length(CharSequence text) {
        var length = 0L;
        for (var index = 0; index < text.length(); index++) {
            var character = text.charAt(index);
            if (character >= ONE_BYTE_MINIMUM && character <= ONE_BYTE_MAXIMUM) {
                length += 1;
            } else if (character <= TWO_BYTE_MAXIMUM) {
                length += 2;
            } else {
                length += THREE_BYTES;
            }
        }
        return length;
    }
}
