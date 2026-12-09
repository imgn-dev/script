package be.imgn.script.internal.syntax;

import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.syntax.Expression.BlockExpression;
import be.imgn.script.internal.syntax.Expression.ErrorExpression;
import be.imgn.script.internal.syntax.Expression.IfArm;
import be.imgn.script.internal.syntax.Expression.IfExpression;
import be.imgn.script.internal.syntax.Expression.NameExpression;
import be.imgn.script.internal.syntax.FunctionDeclaration.Parameter;
import be.imgn.script.internal.syntax.Statement.Assignment;
import be.imgn.script.internal.syntax.Statement.BlockStatement;
import be.imgn.script.internal.syntax.Statement.BreakStatement;
import be.imgn.script.internal.syntax.Statement.ConstantDeclaration;
import be.imgn.script.internal.syntax.Statement.ContinueStatement;
import be.imgn.script.internal.syntax.Statement.ExpressionStatement;
import be.imgn.script.internal.syntax.Statement.ForStatement;
import be.imgn.script.internal.syntax.Statement.IfStatement;
import be.imgn.script.internal.syntax.Statement.ReturnStatement;
import be.imgn.script.internal.syntax.Statement.VariableDeclaration;
import be.imgn.script.internal.syntax.Statement.WhileStatement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/// Builds the syntax tree of a module from its tokens by recursive descent; [ExpressionParser] parses expressions.
///
/// Error recovery (design 8.2): a statement with a syntax error is reported once and dropped, and the parser skips to
/// the end of the statement (see [TokenStream#skipToStatementEnd()]). A declaration whose name parsed is kept, with an
/// erroneous initialiser, so that its name is still declared and its uses report nothing more. A missing `;` before a
/// token on a new line is reported and the next line is parsed normally.
public final class Parser {

    private static final Map<TokenKind, AssignmentOperator> ASSIGNMENT_OPERATORS_BY_TOKEN = Arrays.stream(
                    AssignmentOperator.values())
            .collect(Collectors.toUnmodifiableMap(AssignmentOperator::tokenKind, Function.identity()));

    private final SourceText source;
    private final TokenStream tokens;
    private final ExpressionParser expressions;
    private final PatternParser patterns;

    private Parser(SourceText source, List<Token> tokens, DiagnosticBag diagnostics) {
        this.source = source;
        this.tokens = new TokenStream(source, tokens, diagnostics);
        this.expressions = new ExpressionParser(this.tokens, this);
        this.patterns = new PatternParser(this.tokens);
    }

    /// Parses `tokens`, which must end with [TokenKind#END_OF_FILE], and reports syntax errors to `diagnostics`.
    public static ModuleSyntax parse(SourceText source, List<Token> tokens, DiagnosticBag diagnostics) {
        return new Parser(source, tokens, diagnostics).parseModule();
    }

    /// Parses `tokens` as a snippet (milestone 2 design 6.1): the contents of a block up to the end of the text, where
    /// a final expression without `;` is the trailing expression. `tokens` must end with [TokenKind#END_OF_FILE].
    public static SnippetSyntax parseSnippet(SourceText source, List<Token> tokens, DiagnosticBag diagnostics) {
        return new Parser(source, tokens, diagnostics).parseSnippetBody();
    }

    private ModuleSyntax parseModule() {
        var items = new ArrayList<TopLevelItem>();
        while (!tokens.at(TokenKind.END_OF_FILE)) {
            var itemStart = tokens.position();
            var item = startsFunction() ? parseFunction() : parseStatementWithRecovery(null);
            if (tokens.abandoned()) {
                tokens.skipAbandonedItem(itemStart);
                // A function stays declared, so that its calls report nothing more.
                if (item instanceof FunctionDeclaration function) {
                    items.add(function.abandoned());
                }
            } else if (item != null) {
                items.add(item);
            }
        }
        return new ModuleSyntax(source, items);
    }

    /// Parses the statements of a snippet like those of a block, with the end of the text in place of the `}`.
    private SnippetSyntax parseSnippetBody() {
        var start = tokens.current().span().start();
        var statements = new ArrayList<Statement>();
        Expression trailingExpression = null;
        while (!tokens.at(TokenKind.END_OF_FILE)) {
            var itemStart = tokens.position();
            var itemSpan = tokens.current().span();
            var statement = parseStatementWithRecovery(TokenKind.END_OF_FILE);
            if (tokens.abandoned()) {
                tokens.skipAbandonedItem(itemStart);
                continue;
            }
            var atEnd = tokens.at(TokenKind.END_OF_FILE);
            if (statement == null) {
                if (atEnd) {
                    // As in a block: the last item had an error, so the value is erroneous too, which silences it.
                    trailingExpression = new ErrorExpression(itemSpan);
                }
            } else if (atEnd && endsBlockWithValue(statement)) {
                trailingExpression = toTrailingExpression(statement);
            } else {
                statements.add(statement);
            }
        }
        var span = tokens.position() == 0
                ? SourceSpan.emptyAt(0)
                : new SourceSpan(start, tokens.previous().span().end());
        return new SnippetSyntax(source, new Block(statements, trailingExpression, span));
    }

    /// Returns whether the current token starts a function declaration: `fn`, or `export fn`.
    private boolean startsFunction() {
        return tokens.at(TokenKind.FN_KEYWORD)
                || (tokens.at(TokenKind.EXPORT_KEYWORD) && tokens.peek(1).kind() == TokenKind.FN_KEYWORD);
    }

    /// Parses a function declaration at the top level, with its own error state. A header with a syntax error after
    /// the name keeps the declaration, marked as broken, and parsing resumes at the body's `{` or at the next line
    /// that starts a declaration (design 8.2); a declaration without a name is dropped.
    private @Nullable FunctionDeclaration parseFunction() {
        var enclosingState = tokens.beginStatement();
        try {
            var first = tokens.current();
            var exported = tokens.at(TokenKind.EXPORT_KEYWORD);
            if (exported) {
                tokens.advance();
            }
            tokens.advance();
            var name = tokens.expect(TokenKind.IDENTIFIER);
            var parameters = name.kind() == TokenKind.IDENTIFIER ? parseParameters() : List.<Parameter>of();
            TypeSyntax returnType = null;
            if (!tokens.statementHasError() && tokens.at(TokenKind.ARROW)) {
                tokens.advance();
                returnType = parseType();
            }
            var broken = tokens.statementHasError();
            if (broken) {
                tokens.skipToFunctionBody();
            }
            // The body's own errors are reported whatever happened in the header.
            tokens.clearStatementError();
            var body = broken && !tokens.at(TokenKind.LEFT_BRACE)
                    ? new Block(
                            List.of(),
                            null,
                            SourceSpan.emptyAt(tokens.previous().span().end()))
                    : parseBlock();
            if (name.kind() != TokenKind.IDENTIFIER) {
                return null;
            }
            return new FunctionDeclaration(
                    exported,
                    name.text(),
                    name.span(),
                    parameters,
                    returnType,
                    body,
                    broken,
                    first.span().to(body.span()));
        } finally {
            tokens.endStatement(enclosingState);
        }
    }

    /// Parses `(name: type, ...)`; stops at the first syntax error, which the caller sees in the statement state.
    private List<Parameter> parseParameters() {
        var parameters = new ArrayList<Parameter>();
        if (tokens.expect(TokenKind.LEFT_PARENTHESIS).kind() != TokenKind.LEFT_PARENTHESIS) {
            return parameters;
        }
        while (!tokens.at(TokenKind.RIGHT_PARENTHESIS) && !tokens.statementHasError()) {
            var name = tokens.expect(TokenKind.IDENTIFIER);
            tokens.expect(TokenKind.COLON);
            var type = parseType();
            if (type == null || tokens.statementHasError()) {
                return parameters;
            }
            parameters.add(new Parameter(name.text(), name.span(), type));
            if (!tokens.at(TokenKind.COMMA)) {
                break;
            }
            tokens.advance();
        }
        tokens.expect(TokenKind.RIGHT_PARENTHESIS);
        return parameters;
    }

    /// Parses a statement with its own error state; returns `null` for a statement dropped because of a syntax error.
    ///
    /// @param blockEnd the token that ends the enclosing block (`}`, or the end of the text in a snippet), before
    ///     which an expression without `;` is the block's trailing expression rather than a statement missing its
    ///     `;`; `null` at the top level of a module
    private @Nullable Statement parseStatementWithRecovery(@Nullable TokenKind blockEnd) {
        var enclosingState = tokens.beginStatement();
        try {
            var start = tokens.position();
            var statement = parseStatement(blockEnd);
            var hasError = tokens.statementHasError();
            if (hasError && !tokens.abandoned() && !endedStatement(start)) {
                tokens.skipToStatementEnd();
            }
            if (tokens.position() == start && !tokens.abandoned()) {
                // A token no statement can start with, already reported: skip it and the rest of its statement, so that
                // `return 1;` gives one error rather than a second one for `1;`.
                var skipped = tokens.advance();
                if (skipped.kind() != TokenKind.SEMICOLON && skipped.kind() != TokenKind.RIGHT_BRACE) {
                    tokens.skipToStatementEnd();
                }
            }
            return hasError && !(statement instanceof VariableDeclaration) ? null : statement;
        } finally {
            tokens.endStatement(enclosingState);
        }
    }

    /// Returns whether the statement that started at `start` ended with its own `;` or `}`, so that no skipping is
    /// needed after an error inside it.
    private boolean endedStatement(int start) {
        var last = tokens.previous().kind();
        return tokens.position() > start && (last == TokenKind.SEMICOLON || last == TokenKind.RIGHT_BRACE);
    }

    private Statement parseStatement(@Nullable TokenKind blockEnd) {
        return switch (tokens.currentKind()) {
            case CONST_KEYWORD, LET_KEYWORD, VAR_KEYWORD -> parseDeclaration();
            case IF_KEYWORD -> new IfStatement(parseIf());
            case WHILE_KEYWORD -> parseWhile();
            case FOR_KEYWORD -> parseFor();
            case BREAK_KEYWORD -> new BreakStatement(parseJump());
            case CONTINUE_KEYWORD -> new ContinueStatement(parseJump());
            case RETURN_KEYWORD -> parseReturn();
            case FN_KEYWORD, EXPORT_KEYWORD -> parseMisplacedDeclaration();
            case LEFT_BRACE -> new BlockStatement(parseBlock());
            default -> parseExpressionOrAssignment(blockEnd);
        };
    }

    /// Parses a `const`, `let` or `var` declaration.
    private Statement parseDeclaration() {
        var keyword = tokens.advance();
        var name = tokens.expect(TokenKind.IDENTIFIER);
        if (name.kind() != TokenKind.IDENTIFIER) {
            return erroneousStatement(keyword.span());
        }
        TypeSyntax type = null;
        if (tokens.at(TokenKind.COLON)) {
            tokens.advance();
            type = parseType();
        }
        tokens.expect(TokenKind.EQUAL);
        var initializer = expressions.parseExpression();
        var end = expectStatementEnd();
        if (tokens.statementHasError()) {
            initializer = new ErrorExpression(initializer.span());
        }
        var span = keyword.span().to(end);
        if (keyword.kind() == TokenKind.CONST_KEYWORD) {
            return new ConstantDeclaration(name.text(), name.span(), type, initializer, span);
        }
        var mutable = keyword.kind() == TokenKind.VAR_KEYWORD;
        return new VariableDeclaration(mutable, name.text(), name.span(), type, initializer, span);
    }

    /// Parses a type: a name, optionally followed by `?`.
    private @Nullable TypeSyntax parseType() {
        var name = tokens.expect(TokenKind.IDENTIFIER);
        if (name.kind() != TokenKind.IDENTIFIER) {
            return null;
        }
        if (!tokens.at(TokenKind.QUESTION)) {
            return new TypeSyntax(name.text(), false, name.span());
        }
        var question = tokens.advance();
        return new TypeSyntax(name.text(), true, name.span().to(question.span()));
    }

    /// Parses `for name in iterable { body }`. The iterable is parsed as a condition, since a `{` after it opens the
    /// body.
    private Statement parseFor() {
        var keyword = tokens.advance();
        var name = tokens.expect(TokenKind.IDENTIFIER);
        if (name.kind() != TokenKind.IDENTIFIER) {
            return erroneousStatement(keyword.span());
        }
        tokens.expect(TokenKind.IN_KEYWORD);
        if (!tokens.enterNesting()) {
            tokens.reportNestedTooDeeply();
            return erroneousStatement(keyword.span());
        }
        try {
            var iterable = expressions.parseCondition();
            var body = parseBlock();
            return new ForStatement(
                    name.text(), name.span(), iterable, body, keyword.span().to(body.span()));
        } finally {
            tokens.exitNesting();
        }
    }

    private Statement parseReturn() {
        var keyword = tokens.advance();
        var value = tokens.at(TokenKind.SEMICOLON) ? null : expressions.parseExpression();
        return new ReturnStatement(value, keyword.span().to(expectStatementEnd()));
    }

    /// Reports `fn` inside a block, or `export` before anything but a top-level `fn`, and skips the declaration: a
    /// function by matching its braces, `let` or `var` as a declaration without the `export`, anything else as an
    /// erroneous statement.
    private Statement parseMisplacedDeclaration() {
        var first = tokens.current();
        if (!startsFunction()) {
            tokens.report(DiagnosticCode.ONLY_FUNCTIONS_EXPORTED, first.span());
            tokens.advance();
            if (tokens.at(TokenKind.LET_KEYWORD) || tokens.at(TokenKind.VAR_KEYWORD)) {
                // The variable stays declared, so that its uses report nothing more.
                return parseDeclaration();
            }
            return erroneousStatement(first.span());
        }
        tokens.report(DiagnosticCode.FUNCTION_NOT_AT_TOP_LEVEL, first.span());
        tokens.skipBracedDeclaration();
        return erroneousStatement(first.span());
    }

    /// Parses `break;` or `continue;` and returns its span.
    private SourceSpan parseJump() {
        var keyword = tokens.advance();
        return keyword.span().to(expectStatementEnd());
    }

    private Statement parseWhile() {
        var keyword = tokens.advance();
        if (!tokens.enterNesting()) {
            tokens.reportNestedTooDeeply();
            return erroneousStatement(keyword.span());
        }
        try {
            var condition = expressions.parseCondition();
            var body = parseBlock();
            return new WhileStatement(condition, body, keyword.span().to(body.span()));
        } finally {
            tokens.exitNesting();
        }
    }

    /// Parses an `if` with its `else if` arms and its `else` block; an arm's condition is a `bool` expression or a
    /// `let` (milestone 3 design 4.6). The whole chain is one level of nesting.
    IfExpression parseIf() {
        var keyword = tokens.advance();
        if (!tokens.enterNesting()) {
            tokens.reportNestedTooDeeply();
            return new IfExpression(List.of(), null, keyword.span());
        }
        try {
            var arms = new ArrayList<IfArm>();
            Block elseBlock = null;
            var end = keyword.span();
            while (!tokens.abandoned()) {
                var condition = parseIfCondition();
                var block = parseBlock();
                arms.add(new IfArm(condition, block));
                end = block.span();
                if (!tokens.at(TokenKind.ELSE_KEYWORD)) {
                    break;
                }
                tokens.advance();
                if (!tokens.at(TokenKind.IF_KEYWORD)) {
                    elseBlock = parseBlock();
                    end = elseBlock.span();
                    break;
                }
                tokens.advance();
            }
            return new IfExpression(arms, elseBlock, keyword.span().to(end));
        } finally {
            tokens.exitNesting();
        }
    }

    /// Parses the condition of an `if` arm: a `bool` expression, or `let pattern = scrutinee` (milestone 3 design 4.6).
    private IfCondition parseIfCondition() {
        if (!tokens.at(TokenKind.LET_KEYWORD)) {
            return new IfCondition.BooleanCondition(expressions.parseCondition());
        }
        var keyword = tokens.advance();
        var pattern = patterns.parse();
        tokens.expect(TokenKind.EQUAL);
        var scrutinee = expressions.parseCondition();
        return new IfCondition.LetCondition(pattern, scrutinee, keyword.span().to(scrutinee.span()));
    }

    /// Parses a block. An expression before the closing `}` without a `;`, and a block or `if` statement that ends the
    /// block, form its trailing expression (design 5.1).
    Block parseBlock() {
        if (!tokens.at(TokenKind.LEFT_BRACE)) {
            tokens.reportExpected(TokenKind.LEFT_BRACE);
            return new Block(
                    List.of(), null, SourceSpan.emptyAt(tokens.previous().span().end()));
        }
        var opening = tokens.advance();
        if (!tokens.enterNesting()) {
            tokens.reportNestedTooDeeply();
            return new Block(List.of(), null, opening.span());
        }
        var wasInCondition = tokens.setInCondition(false);
        try {
            return parseBlockContents(opening);
        } finally {
            tokens.setInCondition(wasInCondition);
            tokens.exitNesting();
        }
    }

    private Block parseBlockContents(Token opening) {
        var statements = new ArrayList<Statement>();
        Expression trailingExpression = null;
        while (!tokens.at(TokenKind.RIGHT_BRACE)
                && !tokens.at(TokenKind.END_OF_FILE)
                && !tokens.abandoned()
                && !tokens.atDeclarationInFirstColumn()) {
            var itemStart = tokens.current().span();
            var statement = parseStatementWithRecovery(TokenKind.RIGHT_BRACE);
            var atEnd = tokens.at(TokenKind.RIGHT_BRACE);
            if (statement == null) {
                if (atEnd) {
                    // The last item had an error: the block's value is erroneous too, which silences its uses.
                    trailingExpression = new ErrorExpression(itemStart);
                }
            } else if (atEnd && endsBlockWithValue(statement)) {
                trailingExpression = toTrailingExpression(statement);
            } else {
                statements.add(statement);
            }
        }
        var closing = tokens.expectClosingBrace();
        return new Block(statements, trailingExpression, opening.span().to(closing.span()));
    }

    /// Returns whether the statement just parsed, the last of its block, is the block's trailing expression: an
    /// expression written without `;`, or a block or `if` statement.
    private boolean endsBlockWithValue(Statement statement) {
        return switch (statement) {
            case BlockStatement _, IfStatement _ -> true;
            case ExpressionStatement _ -> tokens.previous().kind() != TokenKind.SEMICOLON;
            default -> false;
        };
    }

    private static Expression toTrailingExpression(Statement statement) {
        return switch (statement) {
            case BlockStatement block -> new BlockExpression(block.block());
            case IfStatement ifStatement -> ifStatement.ifExpression();
            case ExpressionStatement expressionStatement -> expressionStatement.expression();
            default -> throw new IllegalArgumentException("not a trailing expression: " + statement);
        };
    }

    private Statement parseExpressionOrAssignment(@Nullable TokenKind blockEnd) {
        var expression = expressions.parseExpression();
        var assignmentOperator = ASSIGNMENT_OPERATORS_BY_TOKEN.get(tokens.currentKind());
        if (assignmentOperator != null) {
            return parseAssignment(expression, assignmentOperator);
        }
        if (blockEnd != null && tokens.at(blockEnd)) {
            return new ExpressionStatement(expression, expression.span());
        }
        var end = expectStatementEnd();
        return new ExpressionStatement(expression, expression.span().to(end));
    }

    /// Parses the rest of an assignment to `target`, which must be a place: a name, or names separated by `.`
    /// (design 3.2). Whether the place can be assigned is the checker's concern.
    private Statement parseAssignment(Expression target, AssignmentOperator operator) {
        if (!isPath(target)) {
            tokens.report(DiagnosticCode.ONLY_VARIABLE_ASSIGNABLE, target.span());
        }
        var operatorToken = tokens.advance();
        var value = expressions.parseExpression();
        var end = expectStatementEnd();
        return new Assignment(
                target, operator, operatorToken.span(), value, target.span().to(end));
    }

    /// Returns whether `expression` is a path: a name followed by any number of `.name`, without parentheses.
    private static boolean isPath(Expression expression) {
        var current = expression;
        while (current instanceof Expression.MemberAccess access) {
            current = access.receiver();
        }
        return current instanceof NameExpression;
    }

    /// Consumes the `;` that ends a statement and returns its span. A missing `;` is reported at the end of the
    /// previous token; when the next token starts a new line, the statement keeps no error, so that the next
    /// line is parsed normally.
    private SourceSpan expectStatementEnd() {
        if (tokens.at(TokenKind.SEMICOLON)) {
            return tokens.advance().span();
        }
        var hadEarlierError = tokens.statementHasError();
        var previousEnd = tokens.previous().span();
        tokens.reportExpected(TokenKind.SEMICOLON);
        if (!hadEarlierError && tokens.currentStartsLine() && !tokens.at(TokenKind.BAD_TOKEN)) {
            tokens.clearStatementError();
        }
        return previousEnd;
    }

    private static Statement erroneousStatement(SourceSpan span) {
        return new ExpressionStatement(new ErrorExpression(span), span);
    }
}
