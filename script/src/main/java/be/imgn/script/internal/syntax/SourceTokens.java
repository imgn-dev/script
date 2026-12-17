package be.imgn.script.internal.syntax;

import be.imgn.script.SourceToken;
import java.util.ArrayList;
import java.util.List;

/// Turns the tokens and the comments of a source into the tokens an editor colours (milestone 9 design 6.1).
public final class SourceTokens {

    private SourceTokens() {}

    /// Returns the tokens of `source`, lexed as `tokens` with the comments `comments`, in source order: each token
    /// that covers text, and each comment, as the kind an editor colours it by.
    public static List<SourceToken> of(SourceText source, List<Token> tokens, List<SourceSpan> comments) {
        var merged = new ArrayList<SourceToken>(tokens.size() + comments.size());
        var nextComment = 0;
        for (var token : tokens) {
            var span = token.span();
            if (token.kind() == TokenKind.END_OF_FILE || span.start() == span.end()) {
                continue;
            }
            while (nextComment < comments.size() && comments.get(nextComment).start() < span.start()) {
                merged.add(commentOf(source, comments.get(nextComment++)));
            }
            merged.add(new SourceToken(kindOf(token.kind()), source.locationOf(span)));
        }
        while (nextComment < comments.size()) {
            merged.add(commentOf(source, comments.get(nextComment++)));
        }
        return List.copyOf(merged);
    }

    private static SourceToken commentOf(SourceText source, SourceSpan comment) {
        return new SourceToken(SourceToken.Kind.COMMENT, source.locationOf(comment));
    }

    /// Returns the kind an editor colours a token of `kind` by. `_` is a keyword to the eye, and the symbols that
    /// separate or group (brackets, `,`, `;`, `:`, `.`, `->`, `=>`, `?`) are punctuation rather than operators.
    static SourceToken.Kind kindOf(TokenKind kind) {
        return switch (kind) {
            case IDENTIFIER -> SourceToken.Kind.IDENTIFIER;
            case INTEGER_LITERAL, I64_LITERAL, FLOAT_LITERAL -> SourceToken.Kind.NUMBER;
            case STRING_LITERAL, STRING_START, STRING_MIDDLE, STRING_END -> SourceToken.Kind.STRING;
            case UNDERSCORE -> SourceToken.Kind.KEYWORD;
            case LEFT_PARENTHESIS,
                    RIGHT_PARENTHESIS,
                    LEFT_BRACE,
                    RIGHT_BRACE,
                    LEFT_BRACKET,
                    RIGHT_BRACKET,
                    COMMA,
                    DOT,
                    COLON,
                    SEMICOLON,
                    ARROW,
                    FAT_ARROW,
                    QUESTION -> SourceToken.Kind.PUNCTUATION;
            case BAD_TOKEN -> SourceToken.Kind.BAD;
            default -> categoryKindOf(kind.category());
        };
    }

    private static SourceToken.Kind categoryKindOf(TokenCategory category) {
        return switch (category) {
            case KEYWORD -> SourceToken.Kind.KEYWORD;
            case SYMBOL -> SourceToken.Kind.OPERATOR;
            case LITERAL, IDENTIFIER, END_OF_FILE, BAD ->
                throw new IllegalStateException("every token of category " + category + " has its own kind");
        };
    }
}
