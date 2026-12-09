package be.imgn.script.internal.syntax;

import org.jspecify.annotations.Nullable;

/// One token of a source.
///
/// Literal tokens carry their decoded value: an integer literal a `Long` (the magnitude for a decimal literal, which
/// may
/// be 2147483648 so that `-2147483648` can be written; the 32-bit two's complement value for a hexadecimal or binary
/// literal), a float literal a `Float`, a string literal the decoded `String`. A literal that had a lexical error is a
/// [TokenKind#BAD_TOKEN] instead, whose value is a [LexicalProblem] when the parser needs to know the reason.
///
/// @param kind the kind of token
/// @param span where the token is in the source
/// @param text the exact source text of the token
/// @param value the decoded value of a literal, or `null` for other tokens
public record Token(
        TokenKind kind,
        SourceSpan span,
        String text,
        @Nullable Object value) {

    public long integerValue() {
        if (value instanceof Long integer) {
            return integer;
        }
        throw new IllegalStateException("not an integer literal: " + this);
    }

    public float floatValue() {
        if (value instanceof Float floatingPoint) {
            return floatingPoint;
        }
        throw new IllegalStateException("not a float literal: " + this);
    }

    public String stringValue() {
        if (value instanceof String string) {
            return string;
        }
        throw new IllegalStateException("not a string literal: " + this);
    }

    /// Returns whether this is the bad token of a string literal, or of an interpolation, that has no end on its line.
    public boolean isUnterminatedString() {
        return kind == TokenKind.BAD_TOKEN && value instanceof LexicalProblem;
    }

    /// Returns how diagnostics name this token: `'+'`, `identifier 'speed'`, `integer literal`, `end of file`.
    public String describe() {
        if (kind == TokenKind.IDENTIFIER) {
            return "identifier '" + text + "'";
        }
        return kind.describe();
    }
}
