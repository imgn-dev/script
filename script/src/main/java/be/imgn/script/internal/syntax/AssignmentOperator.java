package be.imgn.script.internal.syntax;

import org.jspecify.annotations.Nullable;

/// The assignment operators (`docs/language/07-statements.md` 7): `=` and the compound forms, each of which applies
/// a binary operator.
public enum AssignmentOperator {
    ASSIGN(TokenKind.EQUAL, null),
    ADD(TokenKind.PLUS_EQUAL, BinaryOperator.ADD),
    SUBTRACT(TokenKind.MINUS_EQUAL, BinaryOperator.SUBTRACT),
    MULTIPLY(TokenKind.STAR_EQUAL, BinaryOperator.MULTIPLY),
    DIVIDE(TokenKind.SLASH_EQUAL, BinaryOperator.DIVIDE),
    REMAINDER(TokenKind.PERCENT_EQUAL, BinaryOperator.REMAINDER),
    BIT_AND(TokenKind.AMPERSAND_EQUAL, BinaryOperator.BIT_AND),
    BIT_OR(TokenKind.PIPE_EQUAL, BinaryOperator.BIT_OR),
    BIT_XOR(TokenKind.CARET_EQUAL, BinaryOperator.BIT_XOR),
    SHIFT_LEFT(TokenKind.LESS_LESS_EQUAL, BinaryOperator.SHIFT_LEFT),
    SHIFT_RIGHT(TokenKind.GREATER_GREATER_EQUAL, BinaryOperator.SHIFT_RIGHT),
    SHIFT_RIGHT_UNSIGNED(TokenKind.GREATER_GREATER_GREATER_EQUAL, BinaryOperator.SHIFT_RIGHT_UNSIGNED);

    private final TokenKind tokenKind;
    private final @Nullable BinaryOperator binaryOperator;

    AssignmentOperator(TokenKind tokenKind, @Nullable BinaryOperator binaryOperator) {
        this.tokenKind = tokenKind;
        this.binaryOperator = binaryOperator;
    }

    public TokenKind tokenKind() {
        return tokenKind;
    }

    /// Returns the operator a compound assignment applies, or `null` for `=`.
    public @Nullable BinaryOperator binaryOperator() {
        return binaryOperator;
    }

    /// Returns the operator's source text, as diagnostics show it.
    public String text() {
        var text = tokenKind.fixedText();
        return text == null ? name() : text;
    }
}
