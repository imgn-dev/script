package be.imgn.script.internal.syntax;

import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.syntax.Pattern.BindingPattern;
import be.imgn.script.internal.syntax.Pattern.VariantPattern;
import be.imgn.script.internal.syntax.Pattern.WildcardPattern;
import java.util.EnumSet;
import java.util.Set;

/// Parses the pattern of an `if let` (milestone 3 design 4.6): a name, `_`, or `Ok` or `Err` followed by one
/// parenthesised name or `_`. Any other pattern of `docs/language/16-grammar-summary.md` 16 is reported as not
/// supported until milestone 4 (E0246), and parsing resumes at the `=` after it.
///
/// The supported patterns are a few tokens long, so they are recognised by looking ahead before anything is consumed:
/// what is not one of them can then be skipped up to its `=`, or left in place when no `=` follows.
final class PatternParser {

    /// The variants a pattern can name in milestone 3: those of `Result`.
    private static final Set<String> VARIANT_NAMES = Set.of("Ok", "Err");

    /// The length in tokens of a variant pattern: its name, `(`, the inner name or `_`, and `)`.
    private static final int VARIANT_PATTERN_LENGTH = 4;

    /// The distance [#distanceToEqualSign()] returns when no `=` follows the pattern.
    private static final int NOT_FOUND = -1;

    /// The tokens a pattern of `docs/language/16-grammar-summary.md` 16 is made of, besides brackets. The `=` after
    /// an unsupported pattern is looked for through these only, so that the `=` of a later statement is never taken
    /// for the pattern's.
    private static final Set<TokenKind> PATTERN_TOKENS = EnumSet.of(
            TokenKind.IDENTIFIER,
            TokenKind.UNDERSCORE,
            TokenKind.INTEGER_LITERAL,
            TokenKind.FLOAT_LITERAL,
            TokenKind.STRING_LITERAL,
            TokenKind.TRUE_KEYWORD,
            TokenKind.FALSE_KEYWORD,
            TokenKind.NULL_KEYWORD,
            TokenKind.MINUS,
            TokenKind.DOT,
            TokenKind.DOT_DOT,
            TokenKind.DOT_DOT_EQUAL,
            TokenKind.PIPE,
            TokenKind.COMMA,
            TokenKind.COLON);

    private final TokenStream tokens;

    PatternParser(TokenStream tokens) {
        this.tokens = tokens;
    }

    /// Parses the pattern before the `=` of an `if let` and leaves the parser on that `=`, or where the `=` is
    /// missing. A pattern that is not supported is reported and skipped; the statement then has an error and is
    /// dropped, so the [WildcardPattern] returned in its place is never bound.
    Pattern parse() {
        var supportedLength = supportedPatternLength();
        if (supportedLength > 0 && tokens.peek(supportedLength).kind() == TokenKind.EQUAL) {
            return consumeSupported(supportedLength);
        }
        var equalDistance = distanceToEqualSign();
        if (equalDistance > 0) {
            return skipUnsupported(equalDistance);
        }
        if (supportedLength > 0) {
            // A supported pattern without its '=': the caller reports the missing '='.
            return consumeSupported(supportedLength);
        }
        return reportMissingOrUnsupported(equalDistance);
    }

    /// Returns the length in tokens of the supported pattern at the current token, or 0 if there is none.
    private int supportedPatternLength() {
        if (isNameOrWildcard(tokens.peek(0)) && tokens.peek(1).kind() != TokenKind.LEFT_PARENTHESIS) {
            return 1;
        }
        var isVariant = tokens.peek(0).kind() == TokenKind.IDENTIFIER
                && VARIANT_NAMES.contains(tokens.peek(0).text())
                && tokens.peek(1).kind() == TokenKind.LEFT_PARENTHESIS
                && isNameOrWildcard(tokens.peek(2))
                && tokens.peek(VARIANT_PATTERN_LENGTH - 1).kind() == TokenKind.RIGHT_PARENTHESIS;
        return isVariant ? VARIANT_PATTERN_LENGTH : 0;
    }

    private static boolean isNameOrWildcard(Token token) {
        return token.kind() == TokenKind.IDENTIFIER || token.kind() == TokenKind.UNDERSCORE;
    }

    /// Consumes the supported pattern of `length` tokens at the current token.
    private Pattern consumeSupported(int length) {
        if (length == 1) {
            return nameOrWildcard(tokens.advance());
        }
        var name = tokens.advance();
        tokens.advance();
        var inner = nameOrWildcard(tokens.advance());
        var closing = tokens.advance();
        return new VariantPattern(name.text(), name.span(), inner, name.span().to(closing.span()));
    }

    private static Pattern nameOrWildcard(Token token) {
        return token.kind() == TokenKind.UNDERSCORE
                ? new WildcardPattern(token.span())
                : new BindingPattern(token.text(), token.span());
    }

    /// Returns how many tokens ahead of the current one the `=` after a pattern is, skipping balanced brackets and the
    /// tokens patterns are made of, or [#NOT_FOUND] if another token comes first.
    private int distanceToEqualSign() {
        var depth = 0;
        for (var distance = 0; ; distance++) {
            var kind = tokens.peek(distance).kind();
            if (kind == TokenKind.EQUAL && depth == 0) {
                return distance;
            }
            depth += bracketChange(kind);
            var isPatternToken = PATTERN_TOKENS.contains(kind) || bracketChange(kind) != 0;
            if (depth < 0 || !isPatternToken) {
                return NOT_FOUND;
            }
        }
    }

    private static int bracketChange(TokenKind kind) {
        return switch (kind) {
            case LEFT_PARENTHESIS, LEFT_BRACE, LEFT_BRACKET -> 1;
            case RIGHT_PARENTHESIS, RIGHT_BRACE, RIGHT_BRACKET -> -1;
            default -> 0;
        };
    }

    /// Reports the unsupported pattern made of the `length` tokens at the current token, and skips it.
    private Pattern skipUnsupported(int length) {
        var span = tokens.current().span().to(tokens.peek(length - 1).span());
        tokens.report(DiagnosticCode.PATTERN_NOT_SUPPORTED, span);
        for (var index = 0; index < length; index++) {
            tokens.advance();
        }
        return new WildcardPattern(span);
    }

    /// Reports a pattern that is missing, before an `=` (`equalDistance` 0), or that is not supported and has no `=`
    /// after it, at its first token, which is left in place for the head expression's parser.
    private Pattern reportMissingOrUnsupported(int equalDistance) {
        var span = tokens.current().span();
        if (equalDistance == 0) {
            tokens.reportExpected(TokenKind.IDENTIFIER);
        } else {
            tokens.report(DiagnosticCode.PATTERN_NOT_SUPPORTED, span);
        }
        return new WildcardPattern(span);
    }
}
