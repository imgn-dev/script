package be.imgn.script.internal.syntax;

/// The binary operators the parser knows, with their precedence levels from LANGUAGE.md 6.1 (higher binds tighter).
///
/// Comparison and equality operators are not associative: at most one of each level may appear in a row
/// (`a < b < c` is an error), which [#isChainable()] tells the parser.
public enum BinaryOperator {
    OR(TokenKind.PIPE_PIPE, Precedence.OR, true),
    AND(TokenKind.AMPERSAND_AMPERSAND, Precedence.AND, true),
    EQUAL(TokenKind.EQUAL_EQUAL, Precedence.EQUALITY, false),
    NOT_EQUAL(TokenKind.BANG_EQUAL, Precedence.EQUALITY, false),
    LESS(TokenKind.LESS, Precedence.COMPARISON, false),
    LESS_OR_EQUAL(TokenKind.LESS_EQUAL, Precedence.COMPARISON, false),
    GREATER(TokenKind.GREATER, Precedence.COMPARISON, false),
    GREATER_OR_EQUAL(TokenKind.GREATER_EQUAL, Precedence.COMPARISON, false),
    ADD(TokenKind.PLUS, Precedence.ADDITIVE, true),
    SUBTRACT(TokenKind.MINUS, Precedence.ADDITIVE, true),
    MULTIPLY(TokenKind.STAR, Precedence.MULTIPLICATIVE, true),
    DIVIDE(TokenKind.SLASH, Precedence.MULTIPLICATIVE, true),
    REMAINDER(TokenKind.PERCENT, Precedence.MULTIPLICATIVE, true);

    private final TokenKind tokenKind;
    private final int precedence;
    private final boolean chainable;

    BinaryOperator(TokenKind tokenKind, int precedence, boolean chainable) {
        this.tokenKind = tokenKind;
        this.precedence = precedence;
        this.chainable = chainable;
    }

    public TokenKind tokenKind() {
        return tokenKind;
    }

    public int precedence() {
        return precedence;
    }

    /// Returns whether two operators of this level may follow each other (left-associative), as `a + b + c` may.
    public boolean isChainable() {
        return chainable;
    }

    /// Returns the operator's source text, as diagnostics show it.
    public String text() {
        var text = tokenKind.fixedText();
        return text == null ? name() : text;
    }

    /// The precedence levels of LANGUAGE.md 6.1 that milestone 0 implements.
    private static final class Precedence {
        static final int OR = 1;
        static final int AND = 2;
        static final int EQUALITY = 3;
        static final int COMPARISON = 4;
        static final int ADDITIVE = 10;
        static final int MULTIPLICATIVE = 11;

        private Precedence() {}
    }
}
