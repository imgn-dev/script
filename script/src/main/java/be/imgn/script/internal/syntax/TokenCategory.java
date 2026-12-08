package be.imgn.script.internal.syntax;

/// The broad family of a [TokenKind], used to describe tokens in diagnostics.
public enum TokenCategory {
    LITERAL,
    IDENTIFIER,
    KEYWORD,
    SYMBOL,
    END_OF_FILE,
    BAD
}
