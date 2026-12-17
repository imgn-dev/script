package be.imgn.script.internal.syntax;

import org.jspecify.annotations.Nullable;

/// The kinds of tokens. Keywords and symbols carry their fixed text; every keyword of the language is reserved,
/// `module` too, which no construct uses (`docs/language/03-lexical-structure.md` 3.2).
public enum TokenKind {
    INTEGER_LITERAL(TokenCategory.LITERAL, null, "integer literal"),
    /// An integer literal with the suffix `i64`.
    I64_LITERAL(TokenCategory.LITERAL, null, "integer literal"),
    FLOAT_LITERAL(TokenCategory.LITERAL, null, "float literal"),
    STRING_LITERAL(TokenCategory.LITERAL, null, "string literal"),
    /// The text of an interpolated string before its first `${`.
    STRING_START(TokenCategory.LITERAL, null, "string literal"),
    /// The text of an interpolated string between a `}` that closes an interpolation and the next `${`. Diagnostics
    /// name it by the `}` it starts with.
    STRING_MIDDLE(TokenCategory.LITERAL, null, "'}'"),
    /// The text of an interpolated string after its last interpolation, up to the closing quote. Named like
    /// [#STRING_MIDDLE].
    STRING_END(TokenCategory.LITERAL, null, "'}'"),
    IDENTIFIER(TokenCategory.IDENTIFIER, null, "identifier"),
    UNDERSCORE(TokenCategory.SYMBOL, "_", null),

    AS_KEYWORD(TokenCategory.KEYWORD, "as", null),
    BREAK_KEYWORD(TokenCategory.KEYWORD, "break", null),
    CONST_KEYWORD(TokenCategory.KEYWORD, "const", null),
    CONTINUE_KEYWORD(TokenCategory.KEYWORD, "continue", null),
    COROUTINE_KEYWORD(TokenCategory.KEYWORD, "coroutine", null),
    ELSE_KEYWORD(TokenCategory.KEYWORD, "else", null),
    ENUM_KEYWORD(TokenCategory.KEYWORD, "enum", null),
    EXPORT_KEYWORD(TokenCategory.KEYWORD, "export", null),
    FALSE_KEYWORD(TokenCategory.KEYWORD, "false", null),
    FN_KEYWORD(TokenCategory.KEYWORD, "fn", null),
    FOR_KEYWORD(TokenCategory.KEYWORD, "for", null),
    FROM_KEYWORD(TokenCategory.KEYWORD, "from", null),
    GLOBAL_KEYWORD(TokenCategory.KEYWORD, "global", null),
    IF_KEYWORD(TokenCategory.KEYWORD, "if", null),
    IMPORT_KEYWORD(TokenCategory.KEYWORD, "import", null),
    IN_KEYWORD(TokenCategory.KEYWORD, "in", null),
    LET_KEYWORD(TokenCategory.KEYWORD, "let", null),
    MATCH_KEYWORD(TokenCategory.KEYWORD, "match", null),
    MODULE_KEYWORD(TokenCategory.KEYWORD, "module", null),
    NEW_KEYWORD(TokenCategory.KEYWORD, "new", null),
    NULL_KEYWORD(TokenCategory.KEYWORD, "null", null),
    ON_KEYWORD(TokenCategory.KEYWORD, "on", null),
    OPERATOR_KEYWORD(TokenCategory.KEYWORD, "operator", null),
    RETURN_KEYWORD(TokenCategory.KEYWORD, "return", null),
    SELF_KEYWORD(TokenCategory.KEYWORD, "self", null),
    START_KEYWORD(TokenCategory.KEYWORD, "start", null),
    STRUCT_KEYWORD(TokenCategory.KEYWORD, "struct", null),
    TRUE_KEYWORD(TokenCategory.KEYWORD, "true", null),
    VAR_KEYWORD(TokenCategory.KEYWORD, "var", null),
    WAIT_KEYWORD(TokenCategory.KEYWORD, "wait", null),
    WHILE_KEYWORD(TokenCategory.KEYWORD, "while", null),

    PLUS(TokenCategory.SYMBOL, "+", null),
    MINUS(TokenCategory.SYMBOL, "-", null),
    STAR(TokenCategory.SYMBOL, "*", null),
    SLASH(TokenCategory.SYMBOL, "/", null),
    PERCENT(TokenCategory.SYMBOL, "%", null),
    AMPERSAND(TokenCategory.SYMBOL, "&", null),
    PIPE(TokenCategory.SYMBOL, "|", null),
    CARET(TokenCategory.SYMBOL, "^", null),
    TILDE(TokenCategory.SYMBOL, "~", null),
    LESS_LESS(TokenCategory.SYMBOL, "<<", null),
    GREATER_GREATER(TokenCategory.SYMBOL, ">>", null),
    GREATER_GREATER_GREATER(TokenCategory.SYMBOL, ">>>", null),
    BANG(TokenCategory.SYMBOL, "!", null),
    AMPERSAND_AMPERSAND(TokenCategory.SYMBOL, "&&", null),
    PIPE_PIPE(TokenCategory.SYMBOL, "||", null),
    EQUAL_EQUAL(TokenCategory.SYMBOL, "==", null),
    BANG_EQUAL(TokenCategory.SYMBOL, "!=", null),
    LESS(TokenCategory.SYMBOL, "<", null),
    LESS_EQUAL(TokenCategory.SYMBOL, "<=", null),
    GREATER(TokenCategory.SYMBOL, ">", null),
    GREATER_EQUAL(TokenCategory.SYMBOL, ">=", null),
    EQUAL(TokenCategory.SYMBOL, "=", null),
    PLUS_EQUAL(TokenCategory.SYMBOL, "+=", null),
    MINUS_EQUAL(TokenCategory.SYMBOL, "-=", null),
    STAR_EQUAL(TokenCategory.SYMBOL, "*=", null),
    SLASH_EQUAL(TokenCategory.SYMBOL, "/=", null),
    PERCENT_EQUAL(TokenCategory.SYMBOL, "%=", null),
    AMPERSAND_EQUAL(TokenCategory.SYMBOL, "&=", null),
    PIPE_EQUAL(TokenCategory.SYMBOL, "|=", null),
    CARET_EQUAL(TokenCategory.SYMBOL, "^=", null),
    LESS_LESS_EQUAL(TokenCategory.SYMBOL, "<<=", null),
    GREATER_GREATER_EQUAL(TokenCategory.SYMBOL, ">>=", null),
    GREATER_GREATER_GREATER_EQUAL(TokenCategory.SYMBOL, ">>>=", null),
    LEFT_PARENTHESIS(TokenCategory.SYMBOL, "(", null),
    RIGHT_PARENTHESIS(TokenCategory.SYMBOL, ")", null),
    LEFT_BRACE(TokenCategory.SYMBOL, "{", null),
    RIGHT_BRACE(TokenCategory.SYMBOL, "}", null),
    LEFT_BRACKET(TokenCategory.SYMBOL, "[", null),
    RIGHT_BRACKET(TokenCategory.SYMBOL, "]", null),
    COMMA(TokenCategory.SYMBOL, ",", null),
    DOT(TokenCategory.SYMBOL, ".", null),
    DOT_DOT(TokenCategory.SYMBOL, "..", null),
    DOT_DOT_EQUAL(TokenCategory.SYMBOL, "..=", null),
    COLON(TokenCategory.SYMBOL, ":", null),
    SEMICOLON(TokenCategory.SYMBOL, ";", null),
    ARROW(TokenCategory.SYMBOL, "->", null),
    FAT_ARROW(TokenCategory.SYMBOL, "=>", null),
    QUESTION(TokenCategory.SYMBOL, "?", null),

    END_OF_FILE(TokenCategory.END_OF_FILE, null, "end of file"),
    BAD_TOKEN(TokenCategory.BAD, null, "invalid token");

    private final TokenCategory category;
    private final @Nullable String fixedText;
    private final @Nullable String description;

    TokenKind(TokenCategory category, @Nullable String fixedText, @Nullable String description) {
        this.category = category;
        this.fixedText = fixedText;
        this.description = description;
    }

    public TokenCategory category() {
        return category;
    }

    /// Returns the text of a keyword or symbol, or `null` for kinds whose text varies (literals, identifiers).
    public @Nullable String fixedText() {
        return fixedText;
    }

    /// Returns how diagnostics name a token of this kind: the quoted text for keywords and symbols (`'+'`), a phrase
    /// otherwise (`integer literal`, `end of file`).
    public String describe() {
        if (fixedText != null) {
            return "'" + fixedText + "'";
        }
        return description == null ? name() : description;
    }

    /// Returns how a diagnostic names an expected token of this kind: the quoted text for keywords and symbols
    /// (`';'`), words otherwise (`an identifier`).
    public String describeExpected() {
        if (fixedText != null) {
            return "'" + fixedText + "'";
        }
        return switch (this) {
            case IDENTIFIER -> "an identifier";
            case INTEGER_LITERAL, I64_LITERAL, FLOAT_LITERAL -> "a number";
            case STRING_LITERAL -> "a string";
            case END_OF_FILE -> "the end of the file";
            default -> describe();
        };
    }
}
