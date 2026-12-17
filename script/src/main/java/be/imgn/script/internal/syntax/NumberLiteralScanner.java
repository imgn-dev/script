package be.imgn.script.internal.syntax;

import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.diagnostics.DiagnosticCode;
import org.jspecify.annotations.Nullable;

/// Scans integer, `i64` and float literals (`docs/language/03-lexical-structure.md` 3.3) and decodes their values.
final class NumberLiteralScanner {

    private static final int HEXADECIMAL_RADIX = 16;
    private static final int BINARY_RADIX = 2;
    private static final int MAXIMUM_HEXADECIMAL_DIGITS = 8;
    private static final int MAXIMUM_BINARY_DIGITS = 32;

    /// The largest decimal magnitude a literal may have: 2147483648 is only valid when negated (`-2147483648`).
    private static final long MAXIMUM_DECIMAL_MAGNITUDE = 2_147_483_648L;

    private static final int MAXIMUM_DECIMAL_DIGITS = 10;

    /// The most significant digits an `i64` literal may have: 9223372036854775808 has 19.
    private static final int MAXIMUM_I64_DECIMAL_DIGITS = 19;

    /// The suffix of an `i64` literal.
    private static final String I64_SUFFIX = "i64";

    private final LexerCursor cursor;
    private final DiagnosticBag diagnostics;

    NumberLiteralScanner(LexerCursor cursor, DiagnosticBag diagnostics) {
        this.cursor = cursor;
        this.diagnostics = diagnostics;
    }

    /// Scans the number starting at the current position, which is a decimal digit.
    Token scan() {
        var start = cursor.position();
        var isPrefixed = cursor.current() == '0' && (cursor.peek(1) == 'x' || cursor.peek(1) == 'b');
        return isPrefixed ? scanPrefixedInteger(start) : scanDecimal(start);
    }

    private Token scanPrefixedInteger(int start) {
        var radix = cursor.peek(1) == 'x' ? HEXADECIMAL_RADIX : BINARY_RADIX;
        cursor.advance(2);
        var digitsStart = cursor.position();
        while (Character.digit(cursor.current(), radix) >= 0 || cursor.current() == '_') {
            cursor.advance();
        }
        var digitGroup = cursor.textFrom(digitsStart);
        var hasTrailingCharacters = consumeTrailingWordCharacters();
        var text = cursor.textFrom(start);
        if (hasTrailingCharacters || !isWellFormedDigitGroup(digitGroup)) {
            return malformed(start, text);
        }
        var digits = withoutUnderscores(digitGroup);
        var significantDigits = stripLeadingZeros(digits);
        var maximumDigits = radix == HEXADECIMAL_RADIX ? MAXIMUM_HEXADECIMAL_DIGITS : MAXIMUM_BINARY_DIGITS;
        if (significantDigits.length() > maximumDigits) {
            diagnostics.report(DiagnosticCode.INTEGER_LITERAL_TOO_LARGE, cursor.spanFrom(start), text);
            return badToken(start, text);
        }
        // The literal denotes the 32-bit pattern of its digits, so 0xFFFFFFFF is -1.
        var thirtyTwoBitValue = (int) Long.parseLong(digits, radix);
        return new Token(TokenKind.INTEGER_LITERAL, cursor.spanFrom(start), text, (long) thirtyTwoBitValue);
    }

    private Token scanDecimal(int start) {
        var parts = scanDecimalParts();
        if (!parts.isFloat() && isI64Suffix()) {
            return scanI64(start, parts);
        }
        var hasTrailingCharacters = consumeTrailingWordCharacters();
        var text = cursor.textFrom(start);
        if (hasTrailingCharacters || !parts.isWellFormed()) {
            return malformed(start, text);
        }
        return parts.isFloat() ? decodeFloat(start, text) : decodeDecimalInteger(start, text);
    }

    /// Returns whether the cursor stands on the suffix `i64`, which no other word character follows.
    private boolean isI64Suffix() {
        return cursor.current() == 'i'
                && cursor.peek(1) == '6'
                && cursor.peek(2) == '4'
                && !LexerCursor.isWordCharacter(cursor.peek(I64_SUFFIX.length()));
    }

    /// Scans the suffix `i64` after the digits of a decimal integer literal, and decodes its magnitude: at most
    /// 9223372036854775808, carried as [Long#MIN_VALUE] so that `-9223372036854775808i64` can be written.
    private Token scanI64(int start, DecimalParts parts) {
        cursor.advance(I64_SUFFIX.length());
        var text = cursor.textFrom(start);
        if (!parts.isWellFormed()) {
            return malformed(start, text);
        }
        var digits = stripLeadingZeros(withoutUnderscores(parts.integerDigits()));
        if (digits.length() > MAXIMUM_I64_DECIMAL_DIGITS
                || Long.compareUnsigned(Long.parseUnsignedLong(digits), Long.MIN_VALUE) > 0) {
            diagnostics.report(DiagnosticCode.I64_LITERAL_OUT_OF_RANGE, cursor.spanFrom(start), text);
            return badToken(start, text);
        }
        return new Token(TokenKind.I64_LITERAL, cursor.spanFrom(start), text, Long.parseUnsignedLong(digits));
    }

    private DecimalParts scanDecimalParts() {
        var integerDigits = scanDigitGroup();
        String fractionDigits = null;
        var hasStrayPoint = false;
        if (cursor.current() == '.' && LexerCursor.isDecimalDigit(cursor.peek(1))) {
            cursor.advance();
            fractionDigits = scanDigitGroup();
        } else if (cursor.current() == '.' && cursor.peek(1) != '.') {
            // "1." with no digit after the point. "1..5" is an integer followed by a range operator.
            cursor.advance();
            hasStrayPoint = true;
        }
        String exponentDigits = null;
        if (cursor.current() == 'e' || cursor.current() == 'E') {
            exponentDigits = scanExponent();
        }
        return new DecimalParts(integerDigits, fractionDigits, exponentDigits, hasStrayPoint);
    }

    /// Scans `e`, an optional sign and the exponent digits; returns the digits, empty if there are none.
    private String scanExponent() {
        cursor.advance();
        if (cursor.current() == '+' || cursor.current() == '-') {
            cursor.advance();
        }
        return scanDigitGroup();
    }

    private String scanDigitGroup() {
        var groupStart = cursor.position();
        while (LexerCursor.isDecimalDigit(cursor.current()) || cursor.current() == '_') {
            cursor.advance();
        }
        return cursor.textFrom(groupStart);
    }

    private Token decodeDecimalInteger(int start, String text) {
        var digits = stripLeadingZeros(withoutUnderscores(text));
        if (digits.length() > MAXIMUM_DECIMAL_DIGITS || Long.parseLong(digits) > MAXIMUM_DECIMAL_MAGNITUDE) {
            diagnostics.report(DiagnosticCode.INTEGER_LITERAL_TOO_LARGE, cursor.spanFrom(start), text);
            return badToken(start, text);
        }
        return new Token(TokenKind.INTEGER_LITERAL, cursor.spanFrom(start), text, Long.parseLong(digits));
    }

    private Token decodeFloat(int start, String text) {
        // Float.parseFloat rounds the decimal value to the nearest float, ties to even, as
        // `docs/language/03-lexical-structure.md` 3.3 requires.
        var value = Float.parseFloat(withoutUnderscores(text));
        if (Float.isInfinite(value)) {
            diagnostics.report(DiagnosticCode.FLOAT_LITERAL_OUT_OF_RANGE, cursor.spanFrom(start), text);
            return badToken(start, text);
        }
        return new Token(TokenKind.FLOAT_LITERAL, cursor.spanFrom(start), text, value);
    }

    /// Consumes letters, digits and underscores glued to the number (`1abc`, `0X1F`); returns whether there were any.
    private boolean consumeTrailingWordCharacters() {
        var start = cursor.position();
        while (LexerCursor.isWordCharacter(cursor.current())) {
            cursor.advance();
        }
        return cursor.position() > start;
    }

    private Token malformed(int start, String text) {
        diagnostics.report(DiagnosticCode.MALFORMED_NUMBER, cursor.spanFrom(start), text);
        return badToken(start, text);
    }

    private Token badToken(int start, String text) {
        return new Token(TokenKind.BAD_TOKEN, cursor.spanFrom(start), text, null);
    }

    /// A group of digits is well formed when it is not empty and underscores only separate digits.
    private static boolean isWellFormedDigitGroup(String group) {
        return !group.isEmpty() && !group.startsWith("_") && !group.endsWith("_") && !group.contains("__");
    }

    private static String withoutUnderscores(String text) {
        return text.replace("_", "");
    }

    private static String stripLeadingZeros(String digits) {
        var firstSignificant = 0;
        while (firstSignificant < digits.length() - 1 && digits.charAt(firstSignificant) == '0') {
            firstSignificant++;
        }
        return digits.substring(firstSignificant);
    }

    /// The digit groups of a decimal literal, as scanned: the fraction and exponent are `null` when absent.
    private record DecimalParts(
            String integerDigits,
            @Nullable String fractionDigits,
            @Nullable String exponentDigits,
            boolean hasStrayPoint) {

        boolean isFloat() {
            return fractionDigits != null || exponentDigits != null;
        }

        boolean isWellFormed() {
            return !hasStrayPoint
                    && isWellFormedDigitGroup(integerDigits)
                    && (fractionDigits == null || isWellFormedDigitGroup(fractionDigits))
                    && (exponentDigits == null || isWellFormedDigitGroup(exponentDigits));
        }
    }
}
