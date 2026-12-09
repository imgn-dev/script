package be.imgn.script.internal.syntax;

/// The prefix operators the parser knows (`docs/language/06-expressions.md` 6.1, level 12).
public enum UnaryOperator {
    NEGATE(TokenKind.MINUS),
    NOT(TokenKind.BANG),
    BIT_NOT(TokenKind.TILDE);

    private final TokenKind tokenKind;

    UnaryOperator(TokenKind tokenKind) {
        this.tokenKind = tokenKind;
    }

    public TokenKind tokenKind() {
        return tokenKind;
    }

    /// Returns the operator's source text, as diagnostics show it.
    public String text() {
        var text = tokenKind.fixedText();
        return text == null ? name() : text;
    }
}
