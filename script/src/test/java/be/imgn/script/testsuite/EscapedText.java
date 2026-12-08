package be.imgn.script.testsuite;

/// Decodes the text of an `// expect escaped:` directive, written with the language's string escapes.
final class EscapedText {

    private static final int HEXADECIMAL_RADIX = 16;

    private EscapedText() {}

    static String decode(String escaped, int line) {
        var decoded = new StringBuilder();
        var index = 0;
        while (index < escaped.length()) {
            var character = escaped.charAt(index);
            if (character != '\\') {
                decoded.append(character);
                index++;
            } else {
                index = decodeEscape(escaped, index + 1, decoded, line);
            }
        }
        return decoded.toString();
    }

    /// Decodes the escape whose letter is at `index`, and returns the index after the escape.
    private static int decodeEscape(String escaped, int index, StringBuilder decoded, int line) {
        if (index >= escaped.length()) {
            throw malformed(line);
        }
        var letter = escaped.charAt(index);
        if (letter == 'u') {
            return decodeUnicodeEscape(escaped, index + 1, decoded, line);
        }
        decoded.append(
                switch (letter) {
                    case 'n' -> '\n';
                    case 'r' -> '\r';
                    case 't' -> '\t';
                    case '0' -> '\0';
                    case '\\', '"', '$' -> letter;
                    default -> throw malformed(line);
                });
        return index + 1;
    }

    private static int decodeUnicodeEscape(String escaped, int braceIndex, StringBuilder decoded, int line) {
        var closingBrace = escaped.indexOf('}', braceIndex);
        if (braceIndex >= escaped.length() || escaped.charAt(braceIndex) != '{' || closingBrace < 0) {
            throw malformed(line);
        }
        var digits = escaped.substring(braceIndex + 1, closingBrace);
        try {
            decoded.appendCodePoint(Integer.parseInt(digits, HEXADECIMAL_RADIX));
        } catch (IllegalArgumentException exception) {
            throw malformed(line);
        }
        return closingBrace + 1;
    }

    private static TestScriptException malformed(int line) {
        return new TestScriptException("malformed escape in 'expect escaped' on line " + line);
    }
}
