package be.imgn.script.internal.syntax;

import be.imgn.script.TrapKind;
import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.syntax.Pattern.AlternativePattern;
import be.imgn.script.internal.syntax.Pattern.BindingPattern;
import be.imgn.script.internal.syntax.Pattern.FieldPattern;
import be.imgn.script.internal.syntax.Pattern.LiteralPattern;
import be.imgn.script.internal.syntax.Pattern.NullPattern;
import be.imgn.script.internal.syntax.Pattern.NumericConstantPattern;
import be.imgn.script.internal.syntax.Pattern.PathPattern;
import be.imgn.script.internal.syntax.Pattern.RangePattern;
import be.imgn.script.internal.syntax.Pattern.StructPattern;
import be.imgn.script.internal.syntax.Pattern.TypePattern;
import be.imgn.script.internal.syntax.Pattern.VariantPattern;
import be.imgn.script.internal.syntax.Pattern.WildcardPattern;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// Parses patterns (milestone 4 design 4.1): alternatives of single patterns, which nest through the parentheses of
/// variants and the fields of structs. The parser only builds the tree; what a name or a path means, and whether a
/// pattern fits its value, is the binder's concern.
///
/// After a syntax error the pattern parsed so far is returned, or a [WildcardPattern] in place of the erroneous
/// part: the statement that holds it has an error, so it is dropped and the pattern is never bound.
final class PatternParser {

    /// The types whose numeric constants are patterns (`i32.max`, `i64.min`, `f32.nan`).
    private static final Set<String> NUMERIC_TYPE_NAMES = Set.of("i32", "i64", "f32");

    /// The length in tokens of a numeric constant: the type's name, `.` and the constant's name.
    private static final int NUMERIC_CONSTANT_LENGTH = 3;

    /// The magnitude of `i32.min`, the one integer literal that is only valid directly after a `-`.
    private static final long MINIMUM_I32_MAGNITUDE = 2_147_483_648L;

    /// How E0111 names a string literal with interpolations, which is not a pattern.
    private static final String INTERPOLATED_STRING = "interpolated string";

    /// What may follow a field name in a struct pattern.
    private static final String AFTER_FIELD_NAME = "':', ',' or '}'";

    /// What may follow a field's pattern in a struct pattern.
    private static final String AFTER_FIELD_PATTERN = "',' or '}'";

    /// What may start a field of a struct pattern, or end it.
    private static final String FIELD_START = "an identifier, '..' or '}'";

    private final TokenStream tokens;
    private final Parser parser;

    PatternParser(TokenStream tokens, Parser parser) {
        this.tokens = tokens;
        this.parser = parser;
    }

    /// Parses a pattern, with its alternatives, and leaves the parser on the token after it. Each call is one level
    /// of nesting.
    Pattern parse() {
        if (!tokens.enterNesting()) {
            tokens.reportNestedTooDeeply();
            return new WildcardPattern(tokens.current().span());
        }
        try {
            return parseAlternatives();
        } finally {
            tokens.exitNesting();
        }
    }

    private Pattern parseAlternatives() {
        var first = parseSingle();
        if (!tokens.at(TokenKind.PIPE)) {
            return first;
        }
        var alternatives = new ArrayList<Pattern>();
        alternatives.add(first);
        while (tokens.at(TokenKind.PIPE) && !tokens.statementHasError()) {
            tokens.advance();
            alternatives.add(parseSingle());
        }
        return new AlternativePattern(
                alternatives, first.span().to(alternatives.getLast().span()));
    }

    private Pattern parseSingle() {
        var token = tokens.current();
        return switch (token.kind()) {
            case UNDERSCORE -> new WildcardPattern(tokens.advance().span());
            case NULL_KEYWORD -> new NullPattern(tokens.advance().span());
            case IDENTIFIER -> parseNamed();
            case INTEGER_LITERAL, I64_LITERAL, FLOAT_LITERAL, STRING_LITERAL, TRUE_KEYWORD, FALSE_KEYWORD, MINUS ->
                parseRangeFrom(parseLiteral());
            case STRING_START -> reportInterpolatedString();
            default -> reportExpectedPattern();
        };
    }

    /// Parses a pattern that starts with a name: a type pattern, a numeric constant, or a path pattern.
    private Pattern parseNamed() {
        var next = tokens.peek(1).kind();
        if (next == TokenKind.IDENTIFIER || next == TokenKind.UNDERSCORE || next == TokenKind.LESS) {
            return parseTypePattern();
        }
        if (atNumericConstant()) {
            return parseRangeFrom(parseNumericConstant(tokens.current(), false));
        }
        return parsePathPattern();
    }

    /// Parses a path, then the variant or struct pattern it starts, if any: a single name alone is a binding, a
    /// longer path a path pattern.
    private Pattern parsePathPattern() {
        var first = tokens.current();
        var path = parsePath();
        var span = first.span().to(tokens.previous().span());
        if (!tokens.statementHasError() && tokens.at(TokenKind.LEFT_PARENTHESIS)) {
            return parseVariant(path, span);
        }
        if (!tokens.statementHasError() && tokens.at(TokenKind.LEFT_BRACE)) {
            return parseStruct(path, span);
        }
        return path.size() == 1 ? new BindingPattern(first.text(), span) : new PathPattern(path, span);
    }

    /// Parses names separated by `.`, where the parser stands on the first; after a syntax error, returns the names
    /// parsed before it.
    private List<String> parsePath() {
        var path = new ArrayList<String>();
        path.add(tokens.advance().text());
        while (tokens.at(TokenKind.DOT) && !tokens.statementHasError()) {
            tokens.advance();
            var name = tokens.expect(TokenKind.IDENTIFIER);
            if (name.kind() == TokenKind.IDENTIFIER) {
                path.add(name.text());
            }
        }
        return path;
    }

    /// Returns whether the parser stands on a numeric constant: `i32` or `f32`, `.` and a name, which no `.`, `(`
    /// or `{` follows.
    private boolean atNumericConstant() {
        var after = tokens.peek(NUMERIC_CONSTANT_LENGTH).kind();
        return tokens.at(TokenKind.IDENTIFIER)
                && NUMERIC_TYPE_NAMES.contains(tokens.current().text())
                && tokens.peek(1).kind() == TokenKind.DOT
                && tokens.peek(2).kind() == TokenKind.IDENTIFIER
                && after != TokenKind.DOT
                && after != TokenKind.LEFT_PARENTHESIS
                && after != TokenKind.LEFT_BRACE;
    }

    /// Parses `i32.name` or `f32.name`, where the parser stands on the type's name; `start` is the first token of
    /// the pattern, its `-` when `negated`.
    private Pattern parseNumericConstant(Token start, boolean negated) {
        var typeName = tokens.advance();
        tokens.advance();
        var constantName = tokens.advance();
        return new NumericConstantPattern(
                typeName.text(), constantName.text(), negated, start.span().to(constantName.span()));
    }

    /// Parses `Type name` or `Type _`, the type with its type arguments, if any.
    private Pattern parseTypePattern() {
        var name = tokens.advance();
        var arguments = new ArrayList<TypeSyntax>();
        var typeEnd = name.span();
        if (tokens.at(TokenKind.LESS)) {
            var closing = parser.parseTypeArguments(arguments);
            if (closing == null) {
                return new WildcardPattern(name.span().to(tokens.previous().span()));
            }
            typeEnd = closing;
        }
        var type = new TypeSyntax.Named(
                null, name.text(), arguments, false, name.span().to(typeEnd));
        if (tokens.at(TokenKind.UNDERSCORE)) {
            return new TypePattern(type, null, name.span().to(tokens.advance().span()));
        }
        var binding = tokens.expect(TokenKind.IDENTIFIER);
        if (binding.kind() != TokenKind.IDENTIFIER) {
            return new WildcardPattern(type.span());
        }
        return new TypePattern(type, binding.text(), name.span().to(binding.span()));
    }

    /// Parses the parenthesised patterns of a variant pattern after its `path`, written at `pathSpan`: any
    /// number of patterns separated by `,`, with an optional trailing comma.
    private Pattern parseVariant(List<String> path, SourceSpan pathSpan) {
        tokens.advance();
        var arguments = new ArrayList<Pattern>();
        while (!tokens.at(TokenKind.RIGHT_PARENTHESIS) && !tokens.statementHasError()) {
            arguments.add(parse());
            if (!tokens.at(TokenKind.COMMA)) {
                break;
            }
            tokens.advance();
        }
        var closing = tokens.expect(TokenKind.RIGHT_PARENTHESIS);
        return new VariantPattern(path, pathSpan, arguments, pathSpan.to(closing.span()));
    }

    /// Parses the field patterns of a struct pattern after its `path`, written at `pathSpan`, from its `{`:
    /// fields separated by `,`, then optionally `..`, then `}`. After a syntax error inside the braces, the parser
    /// skips past their `}`, so that recovery does not take it for the end of an enclosing block.
    private Pattern parseStruct(List<String> path, SourceSpan pathSpan) {
        tokens.advance();
        var fields = new ArrayList<FieldPattern>();
        var rest = false;
        while (!tokens.at(TokenKind.RIGHT_BRACE) && !tokens.statementHasError()) {
            if (tokens.at(TokenKind.DOT_DOT)) {
                tokens.advance();
                rest = true;
                break;
            }
            var field = parseField();
            if (field == null) {
                break;
            }
            fields.add(field);
            if (!tokens.at(TokenKind.COMMA)) {
                if (!tokens.at(TokenKind.RIGHT_BRACE)) {
                    reportExpected(field.pattern() == null ? AFTER_FIELD_NAME : AFTER_FIELD_PATTERN);
                }
                break;
            }
            tokens.advance();
        }
        if (!tokens.statementHasError()) {
            var closing = tokens.expect(TokenKind.RIGHT_BRACE);
            if (closing.kind() == TokenKind.RIGHT_BRACE) {
                return new StructPattern(path, pathSpan, fields, rest, pathSpan.to(closing.span()));
            }
        }
        if (!tokens.abandoned()) {
            tokens.skipRestOfBody();
        }
        return new StructPattern(
                path, pathSpan, fields, rest, pathSpan.to(tokens.previous().span()));
    }

    /// Parses a field of a struct pattern, `name` or `name: pattern`, or reports that none is there and returns
    /// `null`.
    private @Nullable FieldPattern parseField() {
        if (!tokens.at(TokenKind.IDENTIFIER)) {
            reportExpected(FIELD_START);
            return null;
        }
        var name = tokens.advance();
        if (!tokens.at(TokenKind.COLON)) {
            return new FieldPattern(name.text(), name.span(), null);
        }
        tokens.advance();
        return new FieldPattern(name.text(), name.span(), parse());
    }

    /// Returns `low` or, if `..` or `..=` follows it, the range from `low` to the bound after it.
    private Pattern parseRangeFrom(Pattern low) {
        var kind = tokens.currentKind();
        if (kind != TokenKind.DOT_DOT && kind != TokenKind.DOT_DOT_EQUAL) {
            return low;
        }
        tokens.advance();
        var high = parseRangeBound();
        return new RangePattern(
                low, high, kind == TokenKind.DOT_DOT_EQUAL, low.span().to(high.span()));
    }

    /// Parses the upper bound of a range: a literal or a numeric constant.
    private Pattern parseRangeBound() {
        if (atNumericConstant()) {
            return parseNumericConstant(tokens.current(), false);
        }
        return switch (tokens.currentKind()) {
            case INTEGER_LITERAL, I64_LITERAL, FLOAT_LITERAL, STRING_LITERAL, TRUE_KEYWORD, FALSE_KEYWORD, MINUS ->
                parseLiteral();
            case STRING_START -> reportInterpolatedString();
            default -> reportExpectedPattern();
        };
    }

    /// Parses a literal, or `-` and a number or a numeric constant, where the parser stands on its first token,
    /// which must be one of those [#parseSingle()] sends here.
    private Pattern parseLiteral() {
        var token = tokens.current();
        return switch (token.kind()) {
            case MINUS -> parseNegated();
            case INTEGER_LITERAL -> parseIntegerLiteral();
            case I64_LITERAL -> parseLongLiteral();
            case FLOAT_LITERAL -> new LiteralPattern(tokens.advance().floatValue(), token.span());
            case STRING_LITERAL -> new LiteralPattern(tokens.advance().stringValue(), token.span());
            default -> new LiteralPattern(tokens.advance().kind() == TokenKind.TRUE_KEYWORD, token.span());
        };
    }

    /// Parses `-` followed by an integer, a float or a numeric constant: `-1`, `-2147483648`, `-0.0`, `-5i64`,
    /// `-f32.infinity`.
    private Pattern parseNegated() {
        var minus = tokens.advance();
        if (atNumericConstant()) {
            return parseNumericConstant(minus, true);
        }
        if (tokens.at(TokenKind.FLOAT_LITERAL) || tokens.at(TokenKind.I64_LITERAL)) {
            var literal = tokens.advance();
            // The magnitude 9223372036854775808 is carried as Long.MIN_VALUE, which negation leaves as it is.
            Object negatedValue = literal.kind() == TokenKind.FLOAT_LITERAL
                    ? (Object) (-literal.floatValue())
                    : (Object) (-literal.integerValue());
            return new LiteralPattern(negatedValue, minus.span().to(literal.span()));
        }
        var literal = tokens.expect(TokenKind.INTEGER_LITERAL);
        if (literal.kind() != TokenKind.INTEGER_LITERAL) {
            return new WildcardPattern(minus.span());
        }
        return negatedInteger(minus, literal);
    }

    /// Returns the pattern of the `i32` literal `literal` negated by `minus`. Hexadecimal and binary literals carry
    /// their 32-bit value, which the minus negates as in expressions: `-0x80000000` negates `i32.min`, which would
    /// trap, and is reported.
    private Pattern negatedInteger(Token minus, Token literal) {
        var negatedValue = -literal.integerValue();
        var span = minus.span().to(literal.span());
        if (negatedValue != (int) negatedValue) {
            tokens.report(DiagnosticCode.CONSTANT_TRAPS, span, TrapKind.INTEGER_OVERFLOW.description());
            return new WildcardPattern(span);
        }
        return new LiteralPattern((int) negatedValue, span);
    }

    private Pattern parseIntegerLiteral() {
        var token = tokens.advance();
        if (token.integerValue() == MINIMUM_I32_MAGNITUDE) {
            tokens.report(DiagnosticCode.INTEGER_LITERAL_OUT_OF_RANGE, token.span());
            return new WildcardPattern(token.span());
        }
        return new LiteralPattern((int) token.integerValue(), token.span());
    }

    private Pattern parseLongLiteral() {
        var token = tokens.advance();
        if (token.integerValue() == Long.MIN_VALUE) {
            tokens.report(DiagnosticCode.I64_LITERAL_OUT_OF_RANGE, token.span(), token.text());
            return new WildcardPattern(token.span());
        }
        return new LiteralPattern(token.integerValue(), token.span());
    }

    /// Reports a string literal with interpolations, which is not a pattern (E0111), on the whole string, and skips
    /// it.
    private Pattern reportInterpolatedString() {
        var first = tokens.advance();
        var openStrings = 1;
        while (openStrings > 0
                && !tokens.at(TokenKind.END_OF_FILE)
                && !tokens.current().isUnterminatedString()) {
            var kind = tokens.advance().kind();
            if (kind == TokenKind.STRING_START) {
                openStrings++;
            } else if (kind == TokenKind.STRING_END) {
                openStrings--;
            }
        }
        var span = first.span().to(tokens.previous().span());
        tokens.report(DiagnosticCode.EXPECTED_PATTERN, span, INTERPOLATED_STRING);
        return new WildcardPattern(span);
    }

    /// Reports that a pattern was expected where the current token stands (E0111), at the end of the previous
    /// token, and leaves the current token in place.
    private Pattern reportExpectedPattern() {
        var token = tokens.current();
        tokens.report(
                DiagnosticCode.EXPECTED_PATTERN,
                SourceSpan.emptyAt(tokens.previous().span().end()),
                token.describe());
        return new WildcardPattern(token.span());
    }

    /// Reports that one of the tokens `expected` describes was due at the end of the previous token (E0102).
    private void reportExpected(String expected) {
        tokens.report(
                DiagnosticCode.EXPECTED_TOKEN,
                SourceSpan.emptyAt(tokens.previous().span().end()),
                expected,
                tokens.current().describe());
    }
}
