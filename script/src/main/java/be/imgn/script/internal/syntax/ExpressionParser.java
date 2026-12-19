package be.imgn.script.internal.syntax;

import static java.util.Objects.requireNonNull;

import be.imgn.script.TrapKind;
import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.syntax.Expression.BinaryExpression;
import be.imgn.script.internal.syntax.Expression.BlockExpression;
import be.imgn.script.internal.syntax.Expression.BooleanLiteral;
import be.imgn.script.internal.syntax.Expression.CallExpression;
import be.imgn.script.internal.syntax.Expression.ConstructionExpression;
import be.imgn.script.internal.syntax.Expression.ErrorExpression;
import be.imgn.script.internal.syntax.Expression.FloatLiteral;
import be.imgn.script.internal.syntax.Expression.IndexExpression;
import be.imgn.script.internal.syntax.Expression.IntegerLiteral;
import be.imgn.script.internal.syntax.Expression.InterpolatedString;
import be.imgn.script.internal.syntax.Expression.Lambda;
import be.imgn.script.internal.syntax.Expression.LambdaParameter;
import be.imgn.script.internal.syntax.Expression.ListLiteral;
import be.imgn.script.internal.syntax.Expression.LongLiteral;
import be.imgn.script.internal.syntax.Expression.MapEntry;
import be.imgn.script.internal.syntax.Expression.MapLiteral;
import be.imgn.script.internal.syntax.Expression.MemberAccess;
import be.imgn.script.internal.syntax.Expression.NameExpression;
import be.imgn.script.internal.syntax.Expression.NewExpression;
import be.imgn.script.internal.syntax.Expression.NullLiteral;
import be.imgn.script.internal.syntax.Expression.ParenthesizedExpression;
import be.imgn.script.internal.syntax.Expression.RangeExpression;
import be.imgn.script.internal.syntax.Expression.StartExpression;
import be.imgn.script.internal.syntax.Expression.StringLiteral;
import be.imgn.script.internal.syntax.Expression.UnaryExpression;
import be.imgn.script.internal.syntax.Expression.WaitExpression;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/// Parses expressions: precedence climbing for binary operators (`docs/language/16-grammar-summary.md` 16.1), then
/// prefix operators, postfix calls and primaries.
///
/// Each nesting level costs few stack frames (design 8.4): a parenthesis level is four ([#parseBinary(int)],
/// [#parseUnary()], [#parsePrimary()], [#parseParenthesized()]), so that the deepest expression the nesting limit
/// accepts parses on a modest thread stack.
final class ExpressionParser {

    private static final Map<TokenKind, BinaryOperator> BINARY_OPERATORS_BY_TOKEN = Arrays.stream(
                    BinaryOperator.values())
            .collect(Collectors.toUnmodifiableMap(BinaryOperator::tokenKind, Function.identity()));

    private static final Map<TokenKind, UnaryOperator> UNARY_OPERATORS_BY_TOKEN = Arrays.stream(UnaryOperator.values())
            .collect(Collectors.toUnmodifiableMap(UnaryOperator::tokenKind, Function.identity()));

    private static final int LOWEST_PRECEDENCE = 1;

    /// The level of `..` and `..=` (`docs/language/06-expressions.md` 6.1): above comparisons, below the bitwise
    /// operators.
    private static final int RANGE_PRECEDENCE = 5;

    /// Below every precedence, for a token that is not a binary or range operator.
    private static final int NO_OPERATOR = 0;

    /// The magnitude of `i32.min`, the one integer literal that is only valid directly after a `-`.
    private static final long MINIMUM_I32_MAGNITUDE = 2_147_483_648L;

    /// The contextual word of `wait next;` (milestone 10 design 2.3), which is no keyword: a local may be named
    /// `next`, and is waited on as `wait (next);`.
    private static final String WAIT_NEXT_WORD = "next";

    /// The contextual word of `wait until condition;`, unless `;` follows it.
    private static final String WAIT_UNTIL_WORD = "until";

    /// The contextual words of `wait count ticks;` and `wait 1 tick;`, after the operand: no expression goes on
    /// with an identifier, so they are never part of it.
    private static final String TICKS_WORD = "ticks";

    private static final String TICK_WORD = "tick";

    private final TokenStream tokens;
    private final Parser statements;

    ExpressionParser(TokenStream tokens, Parser statements) {
        this.tokens = tokens;
        this.statements = statements;
    }

    Expression parseExpression() {
        return parseBinary(LOWEST_PRECEDENCE);
    }

    /// Parses a head expression: the condition of an `if` or `while`, the iterable of a `for` or the scrutinee of a
    /// `match`, where a `{` at the outer level opens the body or the arms (design 5.2).
    Expression parseCondition() {
        var wasInCondition = tokens.setInCondition(true);
        try {
            return parseExpression();
        } finally {
            tokens.setInCondition(wasInCondition);
        }
    }

    /// Precedence climbing: parses operands and every operator of at least `minimumPrecedence`. Each call is one level
    /// of nesting, and each operator of a chain such as `1 + 1 + 1` adds a level, as nesting does.
    private Expression parseBinary(int minimumPrecedence) {
        if (!tokens.enterNesting()) {
            return reportNestedTooDeeply();
        }
        try {
            var left = parseUnary();
            var precedence = precedenceAtCurrent();
            var chainLength = 0;
            while (precedence >= minimumPrecedence && !tokens.abandoned()) {
                chainLength++;
                if (tokens.nestingDepth() + chainLength > TokenStream.MAXIMUM_NESTING_DEPTH) {
                    return reportNestedTooDeeply();
                }
                var operatorToken = tokens.advance();
                var right = parseBinary(precedence + 1);
                left = combine(left, operatorToken, right);
                var nextPrecedence = precedenceAtCurrent();
                if (nextPrecedence == precedence) {
                    reportIfNotChainable(operatorToken.kind());
                }
                precedence = nextPrecedence;
            }
            return left;
        } finally {
            tokens.exitNesting();
        }
    }

    /// Returns the precedence of the binary or range operator at the current token, or [#NO_OPERATOR].
    private int precedenceAtCurrent() {
        var kind = tokens.currentKind();
        if (isRange(kind)) {
            return RANGE_PRECEDENCE;
        }
        var operator = BINARY_OPERATORS_BY_TOKEN.get(kind);
        return operator == null ? NO_OPERATOR : operator.precedence();
    }

    private static Expression combine(Expression left, Token operatorToken, Expression right) {
        var span = left.span().to(right.span());
        var kind = operatorToken.kind();
        if (isRange(kind)) {
            return new RangeExpression(left, kind == TokenKind.DOT_DOT_EQUAL, right, operatorToken.span(), span);
        }
        var operator = requireNonNull(BINARY_OPERATORS_BY_TOKEN.get(kind));
        return new BinaryExpression(left, operator, operatorToken.span(), right, span);
    }

    /// Reports the operator at the current token if it follows `previous` at the same level and that level is not
    /// associative: comparisons, equalities and ranges.
    private void reportIfNotChainable(TokenKind previous) {
        if (isRange(previous)) {
            tokens.report(DiagnosticCode.RANGES_CHAINED, tokens.current().span());
        } else if (!requireNonNull(BINARY_OPERATORS_BY_TOKEN.get(previous)).isChainable()) {
            tokens.report(DiagnosticCode.CHAINED_COMPARISON, tokens.current().span());
        }
    }

    private static boolean isRange(TokenKind kind) {
        return kind == TokenKind.DOT_DOT || kind == TokenKind.DOT_DOT_EQUAL;
    }

    /// Parses prefix operators, then a primary and its postfix calls, member accesses and constructions. Each prefix
    /// operator is one level of nesting (`!!!true` has three), as is each call (`f()()()` has three), each member
    /// access and each construction (design 8.4), around all that comes before it.
    private Expression parseUnary() {
        if (isNegativeIntegerLiteral()) {
            return parseNegativeIntegerLiteral();
        }
        var operator = UNARY_OPERATORS_BY_TOKEN.get(tokens.currentKind());
        if (operator != null) {
            return parsePrefixOperation(operator);
        }
        return parsePostfixOperators(parsePrimary());
    }

    /// Parses the postfix operators after `primary`. Each is one level of nesting around `primary` and the operators
    /// before it, which counts for the code inside those operators too: the arguments of the `vec3` call of
    /// `vec3(…).x` are two levels deeper than the expression.
    private Expression parsePostfixOperators(Expression primary) {
        var expression = primary;
        var postfixDepth = 0;
        // The deepest nesting inside the operators read so far, less the operators up to each: each operator read
        // later, such as the `.x` of `vec3(…).x`, is one more level around it.
        var deepestInside = 0;
        while (atPostfixOperator(expression) && !tokens.abandoned()) {
            postfixDepth++;
            if (tokens.nestingDepth() + postfixDepth > TokenStream.MAXIMUM_NESTING_DEPTH) {
                return reportNestedTooDeeply();
            }
            var saved = tokens.markDeepest();
            expression = parsePostfix(expression);
            deepestInside = Math.max(deepestInside, tokens.restoreDeepest(saved) - postfixDepth);
        }
        if (deepestInside + postfixDepth > TokenStream.MAXIMUM_NESTING_DEPTH && !tokens.abandoned()) {
            return reportNestedTooDeeply();
        }
        tokens.reachDeepest(deepestInside + postfixDepth);
        return expression;
    }

    /// Returns whether the current token continues `expression` with a postfix operator: a call, a member access, an
    /// index (milestone 5 design 1.3), or the `{` of a construction after a path.
    private boolean atPostfixOperator(Expression expression) {
        return tokens.at(TokenKind.LEFT_PARENTHESIS)
                || tokens.at(TokenKind.DOT)
                || tokens.at(TokenKind.LEFT_BRACKET)
                || startsConstruction(expression);
    }

    /// Returns whether a `{` after `expression` starts a construction (milestone 4 design 1.2): it follows a path,
    /// and the parser is not at the outer level of a condition, where the `{` opens the body. A construction there
    /// is written in parentheses, which reset the condition's flag; one written without them is still taken for a
    /// construction when its first field cannot start a body, and reported.
    private boolean startsConstruction(Expression expression) {
        return tokens.at(TokenKind.LEFT_BRACE)
                && Parser.isPath(expression)
                && (!tokens.inCondition() || startsFieldList());
    }

    /// Returns whether the `{` the parser stands on is followed by `name:` or `name,`, which start the fields of a
    /// construction and no block.
    private boolean startsFieldList() {
        var next = tokens.peek(2).kind();
        return tokens.peek(1).kind() == TokenKind.IDENTIFIER && (next == TokenKind.COLON || next == TokenKind.COMMA);
    }

    private Expression parsePostfix(Expression expression) {
        if (tokens.at(TokenKind.DOT)) {
            return parseMemberAccess(expression);
        }
        if (tokens.at(TokenKind.LEFT_BRACKET)) {
            return parseIndex(expression);
        }
        if (tokens.at(TokenKind.LEFT_BRACE)) {
            return tokens.inCondition() ? parseConstructionInHead(expression) : parseConstruction(expression);
        }
        return parseCallArguments(expression);
    }

    /// Reports a construction without parentheses in the head of an `if`, `while`, `match` or `for`, then parses it
    /// as if it had them, to its `}`: the mistake is reported once, and the rest of the statement is read as meant.
    private Expression parseConstructionInHead(Expression path) {
        var hadError = tokens.statementHasError();
        tokens.report(
                DiagnosticCode.CONSTRUCTION_IN_HEAD,
                path.span().to(tokens.current().span()));
        if (!hadError) {
            tokens.clearStatementError();
        }
        var wasInCondition = tokens.setInCondition(false);
        try {
            return parseConstruction(path);
        } finally {
            tokens.setInCondition(wasInCondition);
        }
    }

    /// Parses a construction of `path`, from its `{`, where the parser stands: field initialisers separated by `,`,
    /// with an optional trailing comma, then `}`.
    private Expression parseConstruction(Expression path) {
        tokens.advance();
        var initializers = new ArrayList<FieldInitializer>();
        while (!tokens.at(TokenKind.RIGHT_BRACE) && !tokens.statementHasError()) {
            var name = tokens.expect(TokenKind.IDENTIFIER);
            if (name.kind() != TokenKind.IDENTIFIER) {
                break;
            }
            initializers.add(parseFieldInitializer(name));
            if (!tokens.at(TokenKind.COMMA)) {
                break;
            }
            tokens.advance();
        }
        if (tokens.statementHasError()) {
            skipToClosingBrace();
        }
        var closing = tokens.expect(TokenKind.RIGHT_BRACE);
        return new ConstructionExpression(path, initializers, path.span().to(closing.span()));
    }

    /// After an error in a construction: skips to its `}`, so that the statement's recovery does not take that `}`
    /// for the end of an enclosing block, but not past a `;`, which ends the statement.
    private void skipToClosingBrace() {
        var depth = 0;
        while (!tokens.at(TokenKind.SEMICOLON) && !tokens.at(TokenKind.END_OF_FILE)) {
            if (tokens.at(TokenKind.RIGHT_BRACE)) {
                if (depth == 0) {
                    return;
                }
                depth--;
            } else if (tokens.at(TokenKind.LEFT_BRACE)) {
                depth++;
            }
            tokens.advance();
        }
    }

    /// Parses the rest of a field initialiser whose name is `name`: `: value`, or nothing for the shorthand.
    private FieldInitializer parseFieldInitializer(Token name) {
        if (!tokens.at(TokenKind.COLON)) {
            return new FieldInitializer(name.text(), name.span(), null);
        }
        tokens.advance();
        var value = parseBinary(LOWEST_PRECEDENCE);
        return new FieldInitializer(name.text(), name.span(), value);
    }

    private Expression parsePrefixOperation(UnaryOperator operator) {
        if (!tokens.enterNesting()) {
            return reportNestedTooDeeply();
        }
        try {
            var operatorToken = tokens.advance();
            var operand = parseUnary();
            return new UnaryExpression(
                    operator,
                    operatorToken.span(),
                    operand,
                    operatorToken.span().to(operand.span()));
        } finally {
            tokens.exitNesting();
        }
    }

    /// Returns whether the parser stands on a `-` directly before an integer literal that no postfix operator follows:
    /// `-2147483648` is one negative literal, but `-1(2)` is the negation of `1(2)`, since postfix operators bind
    /// tighter than prefix ones.
    private boolean isNegativeIntegerLiteral() {
        return tokens.at(TokenKind.MINUS)
                && (tokens.peek(1).kind() == TokenKind.INTEGER_LITERAL
                        || tokens.peek(1).kind() == TokenKind.I64_LITERAL)
                && tokens.peek(2).kind() != TokenKind.LEFT_PARENTHESIS;
    }

    /// A `-` directly before an integer literal forms one negative literal, which is how `-2147483648` is written.
    private Expression parseNegativeIntegerLiteral() {
        var minus = tokens.advance();
        var literal = tokens.advance();
        if (literal.kind() == TokenKind.I64_LITERAL) {
            // The magnitude 9223372036854775808 is carried as Long.MIN_VALUE, which negation leaves as it is.
            return new LongLiteral(-literal.integerValue(), minus.span().to(literal.span()));
        }
        // Hexadecimal and binary literals carry their 32-bit value, which the minus negates as `i32` arithmetic
        // does: `-0x80000000` negates `i32.min`, which would trap.
        var negatedValue = -literal.integerValue();
        var span = minus.span().to(literal.span());
        if (negatedValue != (int) negatedValue) {
            tokens.report(DiagnosticCode.CONSTANT_TRAPS, span, TrapKind.INTEGER_OVERFLOW.description());
            return new ErrorExpression(span);
        }
        return new IntegerLiteral((int) negatedValue, span);
    }

    private Expression parseMemberAccess(Expression receiver) {
        tokens.advance();
        var name = tokens.expect(TokenKind.IDENTIFIER);
        if (name.kind() != TokenKind.IDENTIFIER) {
            return new ErrorExpression(receiver.span().to(name.span()));
        }
        return new MemberAccess(
                receiver, name.text(), name.span(), receiver.span().to(name.span()));
    }

    /// Parses `[index]` after `receiver`, from its `[`, where the parser stands. The index is a whole expression, so a
    /// block or `if` inside it is not a condition's.
    private Expression parseIndex(Expression receiver) {
        tokens.advance();
        var wasInCondition = tokens.setInCondition(false);
        try {
            var index = parseBinary(LOWEST_PRECEDENCE);
            var closing = tokens.expect(TokenKind.RIGHT_BRACKET);
            return new IndexExpression(receiver, index, receiver.span().to(closing.span()));
        } finally {
            tokens.setInCondition(wasInCondition);
        }
    }

    /// Parses a list or a map literal (milestone 5 design 1.2), from its `[`, where the parser stands: `[:]`, or items
    /// separated by `,`, with an optional trailing comma, then `]`. An item is an element or an entry `key: value`;
    /// a literal whose first item is an entry is a map literal, and an item of the other form is E0116, left out. A
    /// literal is a primary expression: `[` cannot start a block, so it needs no parentheses in a head.
    private Expression parseCollectionLiteral() {
        var opening = tokens.advance();
        var wasInCondition = tokens.setInCondition(false);
        try {
            if (tokens.at(TokenKind.COLON)) {
                tokens.advance();
                var closing = tokens.expect(TokenKind.RIGHT_BRACKET);
                return new MapLiteral(List.of(), opening.span().to(closing.span()));
            }
            var elements = new ArrayList<Expression>();
            var entries = new ArrayList<MapEntry>();
            var isMap = false;
            var first = true;
            while (!tokens.at(TokenKind.RIGHT_BRACKET) && !tokens.statementHasError()) {
                var entry = parseItem(elements, entries, first || !isMap, first || isMap);
                isMap = first ? entry : isMap;
                first = false;
                if (!tokens.at(TokenKind.COMMA)) {
                    break;
                }
                tokens.advance();
            }
            var closing = tokens.expect(TokenKind.RIGHT_BRACKET);
            var span = opening.span().to(closing.span());
            return isMap ? new MapLiteral(entries, span) : new ListLiteral(elements, span);
        } finally {
            tokens.setInCondition(wasInCondition);
        }
    }

    /// Parses an item of a collection literal: an element, added to `elements` if `elementsAllowed`, or an
    /// entry, added to `entries` if `entriesAllowed`; an item of a form not allowed is E0116. Returns whether
    /// it is an entry.
    private boolean parseItem(
            List<Expression> elements, List<MapEntry> entries, boolean elementsAllowed, boolean entriesAllowed) {
        var item = parseBinary(LOWEST_PRECEDENCE);
        if (!tokens.at(TokenKind.COLON)) {
            if (elementsAllowed) {
                elements.add(item);
            } else {
                tokens.report(DiagnosticCode.LITERAL_FORMS_MIXED, item.span());
            }
            return false;
        }
        tokens.advance();
        var value = parseBinary(LOWEST_PRECEDENCE);
        if (entriesAllowed) {
            entries.add(new MapEntry(item, value));
        } else {
            tokens.report(DiagnosticCode.LITERAL_FORMS_MIXED, item.span().to(value.span()));
        }
        return true;
    }

    private Expression parseCallArguments(Expression callee) {
        tokens.advance();
        var arguments = new ArrayList<Expression>();
        var closing = parseArguments(arguments);
        return new CallExpression(callee, arguments, callee.span().to(closing.span()));
    }

    /// Parses `new Type(arguments)` (milestone 3 design 4.1): `new`, the name of a class and its arguments, which
    /// are required, as in a call.
    private Expression parseNew() {
        var keyword = tokens.advance();
        var name = tokens.expect(TokenKind.IDENTIFIER);
        if (name.kind() != TokenKind.IDENTIFIER) {
            return new ErrorExpression(keyword.span().to(name.span()));
        }
        var opening = tokens.expect(TokenKind.LEFT_PARENTHESIS);
        if (opening.kind() != TokenKind.LEFT_PARENTHESIS) {
            return new ErrorExpression(keyword.span().to(name.span()));
        }
        var arguments = new ArrayList<Expression>();
        var closing = parseArguments(arguments);
        return new NewExpression(
                name.text(), name.span(), arguments, keyword.span().to(closing.span()));
    }

    /// Parses the arguments of a call into `arguments`, after its `(`; returns its `)`, or the token found instead.
    private Token parseArguments(List<Expression> arguments) {
        var wasInCondition = tokens.setInCondition(false);
        try {
            while (!tokens.at(TokenKind.RIGHT_PARENTHESIS) && !tokens.statementHasError()) {
                arguments.add(parseBinary(LOWEST_PRECEDENCE));
                if (!tokens.at(TokenKind.COMMA)) {
                    break;
                }
                tokens.advance();
            }
            return tokens.expect(TokenKind.RIGHT_PARENTHESIS);
        } finally {
            tokens.setInCondition(wasInCondition);
        }
    }

    private Expression parsePrimary() {
        var token = tokens.current();
        return switch (token.kind()) {
            // `self` reads the parameter of that name, which only a method declares (milestone 4 design 1.5).
            case IDENTIFIER, SELF_KEYWORD -> new NameExpression(tokens.advance().text(), token.span());
            case LEFT_PARENTHESIS -> parseParenthesized();
            case LEFT_BRACE -> tokens.inCondition() ? reportExpectedExpression() : parseBlockExpression();
            case IF_KEYWORD -> statements.parseIf();
            case MATCH_KEYWORD -> statements.parseMatch();
            case NEW_KEYWORD -> parseNew();
            case FN_KEYWORD -> statements.startsLambda() ? parseLambda() : reportExpectedExpression();
            case START_KEYWORD, WAIT_KEYWORD -> parseStartOrWait();
            case LEFT_BRACKET -> parseCollectionLiteral();
            default -> parseLiteral();
        };
    }

    /// Parses the `start` or the `wait` (milestone 10 design 2.2, 2.4) at the current token.
    private Expression parseStartOrWait() {
        return tokens.current().kind() == TokenKind.START_KEYWORD ? parseStart() : parseWaitExpression();
    }

    /// Parses `start` and the call after it (milestone 10 design 2.2): the primary after `start` and its postfix
    /// operators up to the first call, so that a postfix operator after the call applies to the handle.
    private Expression parseStart() {
        var keyword = tokens.advance();
        var call = parsePrimary();
        while (!(call instanceof CallExpression) && atPostfixOperator(call) && !tokens.abandoned()) {
            call = parsePostfix(call);
        }
        return new StartExpression(call, keyword.span().to(call.span()));
    }

    /// Parses `wait` where a value is expected, which the binder reports (milestone 10 design 2.4), from its
    /// `wait`.
    private Expression parseWaitExpression() {
        var keyword = tokens.advance();
        var operand = parseWaitOperand();
        var end = operand == null ? tokens.previous().span() : operand.span();
        return new WaitExpression(operand, keyword.span().to(end));
    }

    /// Returns whether the tokens after a `wait` start `until condition`: the contextual word `until` not
    /// followed by `;` (milestone 10 design 2.3).
    boolean atWaitUntil() {
        return tokens.at(TokenKind.IDENTIFIER)
                && tokens.current().text().equals(WAIT_UNTIL_WORD)
                && tokens.peek(1).kind() != TokenKind.SEMICOLON;
    }

    /// Returns whether the token after the operand of a `wait` is the contextual word `ticks` or `tick`.
    boolean atTickUnit() {
        if (!tokens.at(TokenKind.IDENTIFIER)) {
            return false;
        }
        var text = tokens.current().text();
        return text.equals(TICKS_WORD) || text.equals(TICK_WORD);
    }

    /// Parses what follows `wait` (milestone 10 design 2.3): `null` for the contextual word `next` followed by
    /// `;`, which it consumes, else an expression.
    @Nullable
    Expression parseWaitOperand() {
        var atNext = tokens.at(TokenKind.IDENTIFIER)
                && tokens.current().text().equals(WAIT_NEXT_WORD)
                && tokens.peek(1).kind() == TokenKind.SEMICOLON;
        if (atNext) {
            tokens.advance();
            return null;
        }
        return parseExpression();
    }

    /// Parses a literal, or reports that an expression was expected.
    private Expression parseLiteral() {
        var token = tokens.current();
        return switch (token.kind()) {
            case INTEGER_LITERAL -> parseIntegerLiteral();
            case I64_LITERAL -> parseLongLiteral();
            case FLOAT_LITERAL -> new FloatLiteral(tokens.advance().floatValue(), token.span());
            case STRING_LITERAL -> new StringLiteral(tokens.advance().stringValue(), token.span());
            case STRING_START -> parseInterpolatedString();
            case TRUE_KEYWORD, FALSE_KEYWORD ->
                new BooleanLiteral(tokens.advance().kind() == TokenKind.TRUE_KEYWORD, token.span());
            case NULL_KEYWORD -> new NullLiteral(tokens.advance().span());
            default -> reportExpectedExpression();
        };
    }

    /// Parses a string with interpolations: its first piece, then each part and the piece after it. Each part is a
    /// whole expression, so a block or `if` inside it is not a condition's. A piece with an error, already
    /// reported by the lexer, makes the string an error expression.
    private Expression parseInterpolatedString() {
        var first = tokens.advance();
        var pieces = new ArrayList<String>();
        var pieceSpans = new ArrayList<SourceSpan>();
        var parts = new ArrayList<Expression>();
        var isValid = addPiece(pieces, pieceSpans, first);
        var wasInCondition = tokens.setInCondition(false);
        try {
            var piece = first;
            while (piece.kind() != TokenKind.STRING_END) {
                parts.add(parseBinary(LOWEST_PRECEDENCE));
                if (!tokens.at(TokenKind.STRING_MIDDLE) && !tokens.at(TokenKind.STRING_END)) {
                    tokens.reportExpected(TokenKind.RIGHT_BRACE);
                    skipRestOfInterpolatedString();
                    return new ErrorExpression(first.span().to(tokens.previous().span()));
                }
                piece = tokens.advance();
                isValid &= addPiece(pieces, pieceSpans, piece);
            }
            var span = first.span().to(piece.span());
            return isValid ? new InterpolatedString(pieces, pieceSpans, parts, span) : new ErrorExpression(span);
        } finally {
            tokens.setInCondition(wasInCondition);
        }
    }

    /// Adds the text and the span of a string piece; returns whether it had a text, rather than an error.
    private static boolean addPiece(List<String> pieces, List<SourceSpan> pieceSpans, Token piece) {
        var text = piece.value() instanceof String string ? string : "";
        pieces.add(text);
        pieceSpans.add(piece.span());
        return piece.value() != null;
    }

    /// After an error in an interpolation: skips to the end of the string, which the lexer guarantees is on the same
    /// line, or to the bad token that ends the line.
    private void skipRestOfInterpolatedString() {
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
    }

    /// Parses a lambda (milestone 6 design 1.2), from its `fn`, which `(` follows: its parameters, an optional
    /// `-> type`, then `=> expression`, whose expression extends as far to the right as possible, or a block. In
    /// the head of an `if`, `while`, `for` or `match`, a `{` opens the statement's body, so a block body there
    /// needs parentheses around the lambda (rule 4). The lambda is one level of nesting.
    private Expression parseLambda() {
        if (!tokens.enterNesting()) {
            return reportNestedTooDeeply();
        }
        try {
            var keyword = tokens.advance();
            tokens.advance();
            var parameters = parseLambdaParameters();
            if (parameters == null) {
                return new ErrorExpression(keyword.span().to(tokens.previous().span()));
            }
            TypeSyntax resultType = null;
            if (tokens.at(TokenKind.ARROW)) {
                tokens.advance();
                resultType = statements.parseType();
                if (resultType == null) {
                    return new ErrorExpression(
                            keyword.span().to(tokens.previous().span()));
                }
            }
            return parseLambdaBody(keyword, parameters, resultType);
        } finally {
            tokens.exitNesting();
        }
    }

    /// Parses the body of the lambda whose `fn` is `keyword`, after its header: `=> expression` or a block.
    private Expression parseLambdaBody(
            Token keyword, List<LambdaParameter> parameters, @Nullable TypeSyntax resultType) {
        if (tokens.at(TokenKind.FAT_ARROW)) {
            tokens.advance();
            var body = parseBinary(LOWEST_PRECEDENCE);
            return new Lambda(
                    parameters, resultType, body, false, keyword.span().to(body.span()));
        }
        if (tokens.at(TokenKind.LEFT_BRACE) && !tokens.inCondition()) {
            var body = parseBlockExpression();
            return new Lambda(parameters, resultType, body, true, keyword.span().to(body.span()));
        }
        tokens.report(
                DiagnosticCode.EXPECTED_TOKEN,
                tokens.current().span(),
                tokens.inCondition() ? "'=>'" : "'=>' or '{'",
                tokens.current().describe());
        return new ErrorExpression(keyword.span().to(tokens.previous().span()));
    }

    /// Parses the parameters of a lambda, after its `(`, and its `)`: names, each with an optional `: type`,
    /// separated by `,`, with an optional trailing comma. Returns `null` after a syntax error.
    @Nullable
    List<LambdaParameter> parseLambdaParameters() {
        var parameters = new ArrayList<LambdaParameter>();
        var wasInCondition = tokens.setInCondition(false);
        try {
            while (!tokens.at(TokenKind.RIGHT_PARENTHESIS)) {
                var name = tokens.expect(TokenKind.IDENTIFIER);
                if (name.kind() != TokenKind.IDENTIFIER) {
                    return null;
                }
                TypeSyntax type = null;
                if (tokens.at(TokenKind.COLON)) {
                    tokens.advance();
                    type = statements.parseType();
                    if (type == null) {
                        return null;
                    }
                }
                parameters.add(new LambdaParameter(name.text(), name.span(), type));
                if (!tokens.at(TokenKind.COMMA)) {
                    break;
                }
                tokens.advance();
            }
            var closing = tokens.expect(TokenKind.RIGHT_PARENTHESIS);
            return closing.kind() == TokenKind.RIGHT_PARENTHESIS ? parameters : null;
        } finally {
            tokens.setInCondition(wasInCondition);
        }
    }

    private Expression parseBlockExpression() {
        return new BlockExpression(statements.parseBlock());
    }

    private Expression parseIntegerLiteral() {
        var token = tokens.advance();
        if (token.integerValue() == MINIMUM_I32_MAGNITUDE) {
            tokens.report(DiagnosticCode.INTEGER_LITERAL_OUT_OF_RANGE, token.span());
            return new ErrorExpression(token.span());
        }
        return new IntegerLiteral((int) token.integerValue(), token.span());
    }

    private Expression parseLongLiteral() {
        var token = tokens.advance();
        if (token.integerValue() == Long.MIN_VALUE) {
            tokens.report(DiagnosticCode.I64_LITERAL_OUT_OF_RANGE, token.span(), token.text());
            return new ErrorExpression(token.span());
        }
        return new LongLiteral(token.integerValue(), token.span());
    }

    private Expression parseParenthesized() {
        var opening = tokens.advance();
        var wasInCondition = tokens.setInCondition(false);
        try {
            var inner = parseBinary(LOWEST_PRECEDENCE);
            var closing = tokens.expect(TokenKind.RIGHT_PARENTHESIS);
            return new ParenthesizedExpression(inner, opening.span().to(closing.span()));
        } finally {
            tokens.setInCondition(wasInCondition);
        }
    }

    private Expression reportExpectedExpression() {
        var token = tokens.current();
        tokens.report(DiagnosticCode.EXPECTED_EXPRESSION, token.span(), token.describe());
        return new ErrorExpression(token.span());
    }

    private Expression reportNestedTooDeeply() {
        tokens.reportNestedTooDeeply();
        return new ErrorExpression(tokens.current().span());
    }
}
