package be.imgn.script.internal.syntax;

/// Why the lexer produced a [TokenKind#BAD_TOKEN], when the parser needs to know: carried as the bad token's value.
public enum LexicalProblem {
    /// A string literal with no closing quote on its line; the token ends at the end of the line.
    UNTERMINATED_STRING,

    /// An interpolation still open at the end of its line; the token is empty, at the end of the line.
    UNTERMINATED_INTERPOLATION
}
