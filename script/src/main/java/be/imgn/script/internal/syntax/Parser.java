package be.imgn.script.internal.syntax;

import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.syntax.Expression.BinaryExpression;
import be.imgn.script.internal.syntax.Expression.BooleanLiteral;
import be.imgn.script.internal.syntax.Expression.CallExpression;
import be.imgn.script.internal.syntax.Expression.ErrorExpression;
import be.imgn.script.internal.syntax.Expression.FloatLiteral;
import be.imgn.script.internal.syntax.Expression.IntegerLiteral;
import be.imgn.script.internal.syntax.Expression.NameExpression;
import be.imgn.script.internal.syntax.Expression.ParenthesizedExpression;
import be.imgn.script.internal.syntax.Expression.StringLiteral;
import be.imgn.script.internal.syntax.Expression.UnaryExpression;
import be.imgn.script.internal.syntax.Statement.ExpressionStatement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/// Builds the syntax tree of a module from its tokens: recursive descent, with precedence climbing for binary
/// operators (LANGUAGE.md 16.1).
///
/// Error recovery keeps one mistake to one diagnostic. Within a statement, only the first syntax error is reported, and
/// none at all once a [TokenKind#BAD_TOKEN] has been met (the lexer already reported it); the parser then skips to
/// after the next `;`. A missing `;` before a token on a new line is reported and the next line is parsed normally.
public final class Parser {

    private static final Map<TokenKind, BinaryOperator> BINARY_OPERATORS_BY_TOKEN = Arrays.stream(
                    BinaryOperator.values())
            .collect(Collectors.toUnmodifiableMap(BinaryOperator::tokenKind, Function.identity()));

    private static final int LOWEST_PRECEDENCE = 1;

    /// The deepest expression the compiler accepts. Every stage walks expressions recursively, so without a
    /// limit a hostile script (thousands of nested parentheses, or a chain of a hundred thousand `+`) would
    /// overflow the compiling thread's stack instead of getting a diagnostic. 256 levels is far beyond any
    /// hand-written expression.
    private static final int MAXIMUM_EXPRESSION_DEPTH = 256;

    /// The magnitude of `i32.min`, the one integer literal that is only valid directly after a `-`.
    private static final long MINIMUM_I32_MAGNITUDE = 2_147_483_648L;

    private final SourceText source;
    private final List<Token> tokens;
    private final DiagnosticBag diagnostics;
    private int position;
    private boolean statementHasError;
    private int expressionDepth;

    /// The line of an unterminated string the parser met in the current statement, or 0. The lexer ends such a string
    /// at the end of its line, so after reporting nothing more the parser resumes at the next line.
    private int unterminatedStringLine;

    private Parser(SourceText source, List<Token> tokens, DiagnosticBag diagnostics) {
        this.source = source;
        this.tokens = tokens;
        this.diagnostics = diagnostics;
    }

    /// Parses `tokens`, which must end with [TokenKind#END_OF_FILE], and reports syntax errors to `diagnostics`.
    public static ModuleSyntax parse(SourceText source, List<Token> tokens, DiagnosticBag diagnostics) {
        return new Parser(source, tokens, diagnostics).parseModule();
    }

    private ModuleSyntax parseModule() {
        var statements = new ArrayList<Statement>();
        while (current().kind() != TokenKind.END_OF_FILE) {
            statementHasError = false;
            unterminatedStringLine = 0;
            var statementStart = position;
            var statement = parseStatement();
            var endedWithSemicolon = position > statementStart && previous().kind() == TokenKind.SEMICOLON;
            if (statementHasError && !endedWithSemicolon) {
                skipToStatementEnd();
            }
            if (!statementHasError) {
                statements.add(statement);
            }
        }
        return new ModuleSyntax(source, statements);
    }

    private Statement parseStatement() {
        var expression = parseExpression();
        if (current().kind() == TokenKind.SEMICOLON) {
            var semicolon = advance();
            return new ExpressionStatement(expression, expression.span().to(semicolon.span()));
        }
        var hadEarlierError = statementHasError;
        reportExpected(TokenKind.SEMICOLON);
        var startsNewLine = source.lineOf(current().span().start())
                > source.lineOf(previous().span().end());
        if (!hadEarlierError && startsNewLine && current().kind() != TokenKind.BAD_TOKEN) {
            // The missing ';' is reported; resume at the next line without skipping it, so that it is still checked.
            statementHasError = false;
        }
        return new ExpressionStatement(expression, expression.span());
    }

    private Expression parseExpression() {
        return parseBinary(LOWEST_PRECEDENCE);
    }

    /// Precedence climbing: parses operands and every operator of at least `minimumPrecedence`.
    private Expression parseBinary(int minimumPrecedence) {
        if (!enterNesting()) {
            return reportNestedTooDeeply();
        }
        try {
            return parseBinaryOperators(minimumPrecedence);
        } finally {
            expressionDepth--;
        }
    }

    private Expression parseBinaryOperators(int minimumPrecedence) {
        var left = parseUnary();
        var operator = binaryOperatorAtCurrent();
        var chainLength = 0;
        while (operator != null && operator.precedence() >= minimumPrecedence) {
            // Each operator of a chain such as 1 + 1 + 1 adds a level to the tree, as nesting does.
            chainLength++;
            if (expressionDepth + chainLength > MAXIMUM_EXPRESSION_DEPTH) {
                return reportNestedTooDeeply();
            }
            var operatorToken = advance();
            var right = parseBinary(operator.precedence() + 1);
            left = new BinaryExpression(
                    left, operator, operatorToken.span(), right, left.span().to(right.span()));
            var nextOperator = binaryOperatorAtCurrent();
            if (!operator.isChainable() && nextOperator != null && nextOperator.precedence() == operator.precedence()) {
                report(DiagnosticCode.CHAINED_COMPARISON, current().span());
            }
            operator = nextOperator;
        }
        return left;
    }

    private Expression parseUnary() {
        var token = current();
        if (isNegativeIntegerLiteral()) {
            return parseNegativeIntegerLiteral();
        }
        for (var operator : UnaryOperator.values()) {
            if (token.kind() == operator.tokenKind()) {
                return parseUnaryOperation(operator);
            }
        }
        return parsePostfix();
    }

    /// Parses a prefix operator and its operand; each operator is one level of nesting (`!!!true` has three).
    private Expression parseUnaryOperation(UnaryOperator operator) {
        if (!enterNesting()) {
            return reportNestedTooDeeply();
        }
        try {
            var operatorToken = advance();
            var operand = parseUnary();
            return new UnaryExpression(
                    operator,
                    operatorToken.span(),
                    operand,
                    operatorToken.span().to(operand.span()));
        } finally {
            expressionDepth--;
        }
    }

    /// Returns whether the parser stands on a `-` directly before an integer literal that no postfix operator follows:
    /// `-2147483648` is one negative literal, but `-1(2)` is the negation of `1(2)`, since postfix operators bind
    /// tighter than prefix ones.
    private boolean isNegativeIntegerLiteral() {
        return current().kind() == TokenKind.MINUS
                && peek(1).kind() == TokenKind.INTEGER_LITERAL
                && peek(2).kind() != TokenKind.LEFT_PARENTHESIS;
    }

    /// A `-` directly before an integer literal forms one negative literal, which is how `-2147483648` is written.
    private Expression parseNegativeIntegerLiteral() {
        var minus = advance();
        var literal = advance();
        // Hexadecimal and binary literals carry their 32-bit value; negation wraps, as i32 arithmetic does.
        var negatedValue = (int) -literal.integerValue();
        return new IntegerLiteral(negatedValue, minus.span().to(literal.span()));
    }

    private Expression parsePostfix() {
        var expression = parsePrimary();
        var callDepth = 0;
        while (current().kind() == TokenKind.LEFT_PARENTHESIS) {
            callDepth++;
            if (expressionDepth + callDepth > MAXIMUM_EXPRESSION_DEPTH) {
                return reportNestedTooDeeply();
            }
            expression = parseCallArguments(expression);
        }
        return expression;
    }

    /// Enters one level of expression nesting; returns `false` if that goes past [#MAXIMUM_EXPRESSION_DEPTH], in which
    /// case the level is not entered.
    private boolean enterNesting() {
        if (expressionDepth >= MAXIMUM_EXPRESSION_DEPTH) {
            return false;
        }
        expressionDepth++;
        return true;
    }

    private Expression reportNestedTooDeeply() {
        report(DiagnosticCode.EXPRESSION_TOO_DEEP, current().span(), MAXIMUM_EXPRESSION_DEPTH);
        return new ErrorExpression(current().span());
    }

    private Expression parseCallArguments(Expression callee) {
        advance();
        var arguments = new ArrayList<Expression>();
        while (current().kind() != TokenKind.RIGHT_PARENTHESIS && !statementHasError) {
            arguments.add(parseExpression());
            if (current().kind() != TokenKind.COMMA) {
                break;
            }
            advance();
        }
        var closing = expect(TokenKind.RIGHT_PARENTHESIS);
        return new CallExpression(callee, arguments, callee.span().to(closing.span()));
    }

    private Expression parsePrimary() {
        var token = current();
        return switch (token.kind()) {
            case INTEGER_LITERAL -> parseIntegerLiteral();
            case FLOAT_LITERAL -> new FloatLiteral(advance().floatValue(), token.span());
            case STRING_LITERAL -> new StringLiteral(advance().stringValue(), token.span());
            case TRUE_KEYWORD, FALSE_KEYWORD ->
                new BooleanLiteral(advance().kind() == TokenKind.TRUE_KEYWORD, token.span());
            case IDENTIFIER -> new NameExpression(advance().text(), token.span());
            case LEFT_PARENTHESIS -> parseParenthesized();
            default -> reportExpectedExpression();
        };
    }

    private Expression parseIntegerLiteral() {
        var token = advance();
        if (token.integerValue() == MINIMUM_I32_MAGNITUDE) {
            report(DiagnosticCode.INTEGER_LITERAL_OUT_OF_RANGE, token.span());
            return new ErrorExpression(token.span());
        }
        return new IntegerLiteral((int) token.integerValue(), token.span());
    }

    private Expression parseParenthesized() {
        var opening = advance();
        var inner = parseExpression();
        var closing = expect(TokenKind.RIGHT_PARENTHESIS);
        return new ParenthesizedExpression(inner, opening.span().to(closing.span()));
    }

    private Expression reportExpectedExpression() {
        var token = current();
        report(DiagnosticCode.EXPECTED_EXPRESSION, token.span(), token.describe());
        return new ErrorExpression(token.span());
    }

    /// Consumes a token of `kind`, or reports that it is missing and returns the current token without consuming it.
    private Token expect(TokenKind kind) {
        if (current().kind() == kind) {
            return advance();
        }
        reportExpected(kind);
        return current();
    }

    /// Reports a missing token at the end of the previous token, so that the diagnostic is on the line where the token
    /// was due.
    private void reportExpected(TokenKind kind) {
        var expectedText = kind.fixedText() == null ? kind.name() : kind.fixedText();
        var missingAt = SourceSpan.emptyAt(previous().span().end());
        report(DiagnosticCode.EXPECTED_TOKEN, missingAt, expectedText, current().describe());
    }

    /// Reports a syntax error unless this statement already has one, or unless the parser stands on a token the
    /// lexer already reported.
    private void report(DiagnosticCode code, SourceSpan span, Object... arguments) {
        if (current().kind() == TokenKind.BAD_TOKEN) {
            noteBadToken(current());
        }
        if (!statementHasError) {
            diagnostics.report(code, span, arguments);
        }
        statementHasError = true;
    }

    /// Skips to after the next `;`, or, after an unterminated string, to the start of the next line.
    private void skipToStatementEnd() {
        while (current().kind() != TokenKind.END_OF_FILE) {
            if (unterminatedStringLine > 0 && source.lineOf(current().span().start()) > unterminatedStringLine) {
                return;
            }
            if (advance().kind() == TokenKind.SEMICOLON) {
                return;
            }
        }
    }

    private @Nullable BinaryOperator binaryOperatorAtCurrent() {
        return BINARY_OPERATORS_BY_TOKEN.get(current().kind());
    }

    private Token current() {
        return peek(0);
    }

    private Token peek(int distance) {
        var index = Math.min(position + distance, tokens.size() - 1);
        return tokens.get(index);
    }

    private Token previous() {
        return tokens.get(Math.max(position - 1, 0));
    }

    /// Marks the statement as erroneous because of a token the lexer already reported, and remembers the line of an
    /// unterminated string so that recovery can resume on the next line.
    private void noteBadToken(Token badToken) {
        statementHasError = true;
        if (badToken.isUnterminatedString()) {
            unterminatedStringLine = source.lineOf(badToken.span().start());
        }
    }

    /// Consumes the current token and returns it. A bad token marks the statement as erroneous without a diagnostic,
    /// since the lexer reported it. The end-of-file token is never consumed.
    private Token advance() {
        var token = current();
        if (token.kind() == TokenKind.BAD_TOKEN) {
            noteBadToken(token);
        }
        if (token.kind() != TokenKind.END_OF_FILE) {
            position++;
        }
        return token;
    }
}
