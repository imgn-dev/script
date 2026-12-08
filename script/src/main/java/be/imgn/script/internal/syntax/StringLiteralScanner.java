package be.imgn.script.internal.syntax;

import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.diagnostics.DiagnosticCode;

/// Scans string literals (LANGUAGE.md 3.3) and decodes their escapes.
///
/// A string literal may not contain a raw line break: an unterminated string ends at the end of its line, so the next
/// line is lexed normally. Errors inside a string (a bad escape, an unescaped `${`) are reported and scanning continues
/// to the closing quote, so a single mistake produces a single diagnostic.
final class StringLiteralScanner {

    private static final int HEXADECIMAL_RADIX = 16;
    private static final int MAXIMUM_UNICODE_ESCAPE_DIGITS = 6;

    /// The longest string constant a class file can hold, in modified UTF-8 bytes.
    private static final int MAXIMUM_CONSTANT_BYTES = 65_535;

    private static final char ONE_BYTE_MINIMUM = '\u0001';
    private static final char ONE_BYTE_MAXIMUM = '\u007F';
    private static final char TWO_BYTE_MAXIMUM = '\u07FF';
    private static final int THREE_BYTES = 3;

    /// Marks a malformed unicode escape; not a valid code point.
    private static final int NOT_A_CODE_POINT = -1;

    private final LexerCursor cursor;
    private final DiagnosticBag diagnostics;

    StringLiteralScanner(LexerCursor cursor, DiagnosticBag diagnostics) {
        this.cursor = cursor;
        this.diagnostics = diagnostics;
    }

    /// Scans the string starting at the current position, which is a `"`.
    Token scan() {
        var start = cursor.position();
        cursor.advance();
        var decoded = new StringBuilder();
        var isValid = true;
        while (cursor.current() != '"') {
            if (isAtLineEnd()) {
                diagnostics.report(DiagnosticCode.UNTERMINATED_STRING, cursor.spanFrom(start));
                return new Token(
                        TokenKind.BAD_TOKEN,
                        cursor.spanFrom(start),
                        cursor.textFrom(start),
                        LexicalProblem.UNTERMINATED_STRING);
            }
            isValid &= scanCharacter(decoded);
        }
        cursor.advance();
        var text = cursor.textFrom(start);
        if (isValid && !fitsInAClassFileConstant(decoded, start)) {
            isValid = false;
        }
        var kind = isValid ? TokenKind.STRING_LITERAL : TokenKind.BAD_TOKEN;
        return new Token(kind, cursor.spanFrom(start), text, isValid ? decoded.toString() : null);
    }

    /// A string constant is stored in the class file in modified UTF-8 with a 16-bit length, so longer literals are
    /// reported here rather than failing in code generation.
    private boolean fitsInAClassFileConstant(CharSequence decoded, int start) {
        var encodedLength = modifiedUtf8Length(decoded);
        if (encodedLength <= MAXIMUM_CONSTANT_BYTES) {
            return true;
        }
        diagnostics.report(
                DiagnosticCode.STRING_LITERAL_TOO_LONG, cursor.spanFrom(start), encodedLength, MAXIMUM_CONSTANT_BYTES);
        return false;
    }

    /// Returns the length of `text` in the class file's modified UTF-8: one byte for U+0001 to U+007F, two for U+0000
    /// and up to U+07FF, three for every other UTF-16 code unit (a surrogate pair takes six).
    private static long modifiedUtf8Length(CharSequence text) {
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

    private boolean isAtLineEnd() {
        return cursor.atEnd() || cursor.current() == '\n' || cursor.current() == '\r';
    }

    /// Scans one character or escape of the string body; returns whether it was valid.
    private boolean scanCharacter(StringBuilder decoded) {
        if (cursor.current() == '\\') {
            return scanEscape(decoded);
        }
        if (cursor.current() == '$' && cursor.peek(1) == '{') {
            var interpolationStart = cursor.position();
            cursor.advance(2);
            diagnostics.report(DiagnosticCode.INTERPOLATION_NOT_SUPPORTED, cursor.spanFrom(interpolationStart));
            return false;
        }
        decoded.append(cursor.current());
        cursor.advance();
        return true;
    }

    private boolean scanEscape(StringBuilder decoded) {
        var escapeStart = cursor.position();
        cursor.advance();
        if (isAtLineEnd()) {
            // The unterminated string is reported by the caller.
            return false;
        }
        var escaped = cursor.current();
        var simpleEscape = simpleEscapeValue(escaped);
        if (simpleEscape != LexerCursor.END_OF_TEXT || escaped == '0') {
            decoded.append(simpleEscape);
            cursor.advance();
            return true;
        }
        if (escaped == 'u') {
            return scanUnicodeEscape(escapeStart, decoded);
        }
        var escapedCodePoint = cursor.currentCodePoint();
        cursor.advance(Character.charCount(escapedCodePoint));
        diagnostics.report(
                DiagnosticCode.INVALID_ESCAPE, cursor.spanFrom(escapeStart), Character.toString(escapedCodePoint));
        return false;
    }

    /// Returns the character a one-letter escape stands for, or [LexerCursor#END_OF_TEXT] if `escaped` is not one.
    /// The escape `\0` itself stands for that same character, which the caller distinguishes.
    private static char simpleEscapeValue(char escaped) {
        return switch (escaped) {
            case 'n' -> '\n';
            case 'r' -> '\r';
            case 't' -> '\t';
            case '\\' -> '\\';
            case '"' -> '"';
            case '$' -> '$';
            default -> LexerCursor.END_OF_TEXT;
        };
    }

    /// Scans `u{X}` after the backslash: 1 to 6 hexadecimal digits naming a Unicode scalar value.
    private boolean scanUnicodeEscape(int escapeStart, StringBuilder decoded) {
        var codePoint = scanUnicodeEscapeCodePoint();
        if (codePoint == NOT_A_CODE_POINT || !isUnicodeScalarValue(codePoint)) {
            var span = cursor.spanFrom(escapeStart);
            diagnostics.report(DiagnosticCode.INVALID_UNICODE_ESCAPE, span, cursor.textFrom(escapeStart));
            return false;
        }
        decoded.appendCodePoint(codePoint);
        return true;
    }

    /// Scans `u{digits}` and returns the code point, or [#NOT_A_CODE_POINT] if the escape is malformed. Consumes the
    /// closing brace only when it is present.
    private int scanUnicodeEscapeCodePoint() {
        cursor.advance();
        if (cursor.current() != '{') {
            return NOT_A_CODE_POINT;
        }
        cursor.advance();
        var digitsStart = cursor.position();
        while (Character.digit(cursor.current(), HEXADECIMAL_RADIX) >= 0) {
            cursor.advance();
        }
        var digits = cursor.textFrom(digitsStart);
        if (cursor.current() != '}') {
            return NOT_A_CODE_POINT;
        }
        cursor.advance();
        var hasValidLength = !digits.isEmpty() && digits.length() <= MAXIMUM_UNICODE_ESCAPE_DIGITS;
        return hasValidLength ? Integer.parseInt(digits, HEXADECIMAL_RADIX) : NOT_A_CODE_POINT;
    }

    /// A Unicode scalar value is a code point that is not a surrogate.
    private static boolean isUnicodeScalarValue(int codePoint) {
        var isSurrogate = codePoint >= Character.MIN_SURROGATE && codePoint <= Character.MAX_SURROGATE;
        return codePoint <= Character.MAX_CODE_POINT && !isSurrogate;
    }
}
