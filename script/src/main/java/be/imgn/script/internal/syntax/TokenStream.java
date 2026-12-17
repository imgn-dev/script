package be.imgn.script.internal.syntax;

import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.layout.Limits;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/// The parser's position in the tokens, with the state of error recovery and nesting that the statement and
/// expression parsers share.
///
/// Error recovery keeps one mistake to one diagnostic. Within a statement only the first syntax error is reported, and
/// none at all once a [TokenKind#BAD_TOKEN] has been met (the lexer already reported it). Each nested statement starts
/// with a clean slate and restores its enclosing statement's state when it ends, so a mistake inside a block does not
/// silence the rest of the block.
final class TokenStream {

    /// The deepest nesting the compiler accepts (design 8.4). Every stage walks the tree recursively, so without
    /// a limit a hostile script (thousands of nested parentheses or blocks, or a chain of a hundred thousand `+`)
    /// would overflow the compiling thread's stack instead of getting a diagnostic. 256 levels is far beyond
    /// hand-written code.
    static final int MAXIMUM_NESTING_DEPTH = Limits.MAX_SOURCE_NESTING;

    /// The keywords that start a top-level declaration, where recovery from a broken function header stops.
    private static final Set<TokenKind> DECLARATION_KEYWORDS = EnumSet.of(
            TokenKind.FN_KEYWORD,
            TokenKind.COROUTINE_KEYWORD,
            TokenKind.ON_KEYWORD,
            TokenKind.STRUCT_KEYWORD,
            TokenKind.ENUM_KEYWORD,
            TokenKind.EXPORT_KEYWORD,
            TokenKind.CONST_KEYWORD,
            TokenKind.LET_KEYWORD,
            TokenKind.VAR_KEYWORD);

    /// The keywords that start a statement or declaration; recovery stops before one that begins a line.
    private static final Set<TokenKind> STATEMENT_KEYWORDS = EnumSet.of(
            TokenKind.CONST_KEYWORD,
            TokenKind.LET_KEYWORD,
            TokenKind.VAR_KEYWORD,
            TokenKind.FN_KEYWORD,
            TokenKind.COROUTINE_KEYWORD,
            TokenKind.ON_KEYWORD,
            TokenKind.STRUCT_KEYWORD,
            TokenKind.ENUM_KEYWORD,
            TokenKind.EXPORT_KEYWORD,
            TokenKind.IF_KEYWORD,
            TokenKind.MATCH_KEYWORD,
            TokenKind.WHILE_KEYWORD,
            TokenKind.FOR_KEYWORD,
            TokenKind.RETURN_KEYWORD,
            TokenKind.WAIT_KEYWORD,
            TokenKind.BREAK_KEYWORD,
            TokenKind.CONTINUE_KEYWORD);

    /// The tokens that begin with `>`, each with the kind of what follows its first `>`: in a type, such a token is
    /// split so that its `>` closes a type argument list (milestone 4 design 1.1).
    private static final Map<TokenKind, TokenKind> REST_AFTER_GREATER = Map.of(
            TokenKind.GREATER_GREATER, TokenKind.GREATER,
            TokenKind.GREATER_GREATER_GREATER, TokenKind.GREATER_GREATER,
            TokenKind.GREATER_EQUAL, TokenKind.EQUAL,
            TokenKind.GREATER_GREATER_EQUAL, TokenKind.GREATER_EQUAL,
            TokenKind.GREATER_GREATER_GREATER_EQUAL, TokenKind.GREATER_GREATER_EQUAL);

    private final SourceText source;
    private final List<Token> tokens;
    private final DiagnosticBag diagnostics;
    private int position;

    /// The pieces of split tokens (see [#splitGreater()]) not consumed yet, which come before the token at
    /// [#position]. A split replaces a token by two pieces in place, without copying the token list.
    private final List<Token> splitPieces = new ArrayList<>();

    /// The token consumed last, which may be a piece of a split token.
    private Token previousToken;

    private boolean statementHasError;
    private int nestingDepth;

    /// The deepest level of nesting reached since [#markDeepest()] last reset it, counting the levels that postfix
    /// operators read later add around what was read before them.
    private int deepestNesting;

    /// Set when the nesting limit is exceeded: every parsing method then returns at once, and the parser skips the
    /// rest of the top-level item, so that a construct nested thousands of levels deep gives one diagnostic.
    private boolean abandoned;

    /// The position of the token where a missing `}` was last reported: the blocks it leaves unclosed all end there,
    /// and the error is reported once.
    private int missingClosingBraceAt = -1;

    /// The line of an unterminated string the parser met in the current statement, or 0. The lexer ends such a string
    /// at the end of its line, so after reporting nothing more the parser resumes at the next line.
    private int unterminatedStringLine;

    /// Whether the parser is in a head expression (the condition of an `if` or `while`, the iterable of a `for`, the
    /// scrutinee of a `match`), at its outer level, where a `{` opens the body rather than a block expression
    /// (design 5.2).
    private boolean inCondition;

    TokenStream(SourceText source, List<Token> tokens, DiagnosticBag diagnostics) {
        this.source = source;
        this.tokens = tokens;
        this.diagnostics = diagnostics;
        this.previousToken = tokens.getFirst();
    }

    int position() {
        return position;
    }

    Token current() {
        return peek(0);
    }

    TokenKind currentKind() {
        return current().kind();
    }

    boolean at(TokenKind kind) {
        return current().kind() == kind;
    }

    Token peek(int distance) {
        if (distance < splitPieces.size()) {
            return splitPieces.get(distance);
        }
        var index = Math.min(position + distance - splitPieces.size(), tokens.size() - 1);
        return tokens.get(index);
    }

    /// Returns the token consumed last, or the first token when none was.
    Token previous() {
        return previousToken;
    }

    /// Consumes the current token and returns it. A bad token marks the statement as erroneous without a diagnostic,
    /// since the lexer reported it. The end-of-file token is never consumed.
    Token advance() {
        var token = current();
        if (token.kind() == TokenKind.BAD_TOKEN) {
            noteBadToken(token);
        }
        if (!splitPieces.isEmpty()) {
            splitPieces.removeFirst();
            previousToken = token;
        } else if (token.kind() != TokenKind.END_OF_FILE) {
            position++;
            previousToken = token;
        }
        return token;
    }

    /// Consumes a token of `kind`, or reports that it is missing and returns the current token without consuming it.
    Token expect(TokenKind kind) {
        if (at(kind)) {
            return advance();
        }
        reportExpected(kind);
        return current();
    }

    /// When the current token begins with `>` but is longer (`>>`, `>>>`, `>=`, `>>=`, `>>>=`), replaces it by a `>`
    /// followed by the rest, so that the `>` can close a type argument list: `Option<Option<i32>>` and
    /// `let x: Option<i32>= None;` (milestone 4 design 1.1). Returns the current token, which is then the `>`.
    Token splitGreater() {
        var token = current();
        var restKind = REST_AFTER_GREATER.get(token.kind());
        if (restKind == null) {
            return token;
        }
        var start = token.span().start();
        var greaterEnd = start + 1;
        var greater = new Token(TokenKind.GREATER, new SourceSpan(start, greaterEnd), ">", null);
        var restSpan = new SourceSpan(greaterEnd, token.span().end());
        var rest = new Token(restKind, restSpan, token.text().substring(1), null);
        if (splitPieces.isEmpty()) {
            // The token at the position is replaced by its pieces.
            position++;
        } else {
            splitPieces.removeFirst();
        }
        splitPieces.addFirst(rest);
        splitPieces.addFirst(greater);
        return greater;
    }

    /// Reports a missing token at the end of the previous token, so that the diagnostic is on the line where the token
    /// was due.
    void reportExpected(TokenKind kind) {
        var missingAt = SourceSpan.emptyAt(previous().span().end());
        report(
                DiagnosticCode.EXPECTED_TOKEN,
                missingAt,
                kind.describeExpected(),
                current().describe());
    }

    /// Reports a syntax error unless this statement already has one, or unless the parser stands on a token the
    /// lexer already reported.
    void report(DiagnosticCode code, SourceSpan span, Object... arguments) {
        if (at(TokenKind.BAD_TOKEN)) {
            noteBadToken(current());
        }
        if (!statementHasError && !abandoned) {
            diagnostics.report(code, span, arguments);
        }
        statementHasError = true;
    }

    boolean statementHasError() {
        return statementHasError;
    }

    /// Forgets the current statement's error, after a missing `;` that was reported and from which the parser can
    /// resume on the next line.
    void clearStatementError() {
        statementHasError = false;
    }

    /// Starts a statement with no error; returns the enclosing statement's state for [#endStatement(StatementState)].
    StatementState beginStatement() {
        var saved = new StatementState(statementHasError, unterminatedStringLine);
        statementHasError = false;
        unterminatedStringLine = 0;
        return saved;
    }

    void endStatement(StatementState saved) {
        statementHasError = saved.hadError();
        unterminatedStringLine = saved.unterminatedStringLine();
    }

    /// Enters one level of nesting; returns `false`, without entering it, if that goes past the limit.
    boolean enterNesting() {
        if (nestingDepth >= MAXIMUM_NESTING_DEPTH) {
            return false;
        }
        nestingDepth++;
        deepestNesting = Math.max(deepestNesting, nestingDepth);
        return true;
    }

    void exitNesting() {
        nestingDepth--;
    }

    int nestingDepth() {
        return nestingDepth;
    }

    /// Starts measuring the deepest nesting reached from here; returns the deepest reached before, for
    /// [#restoreDeepest(int)].
    int markDeepest() {
        var saved = deepestNesting;
        deepestNesting = nestingDepth;
        return saved;
    }

    /// Returns the deepest nesting reached since [#markDeepest()], and goes on measuring from `saved`.
    int restoreDeepest(int saved) {
        var deepest = deepestNesting;
        deepestNesting = Math.max(saved, deepest);
        return deepest;
    }

    /// Records that code was found to nest `depth` levels deep.
    void reachDeepest(int depth) {
        deepestNesting = Math.max(deepestNesting, depth);
    }

    /// Reports that the code is nested too deeply and abandons the current top-level item.
    void reportNestedTooDeeply() {
        report(DiagnosticCode.NESTED_TOO_DEEPLY, current().span(), MAXIMUM_NESTING_DEPTH);
        abandoned = true;
    }

    boolean abandoned() {
        return abandoned;
    }

    boolean inCondition() {
        return inCondition;
    }

    /// Sets whether the parser is at the outer level of a condition; returns the previous value, to restore after.
    boolean setInCondition(boolean value) {
        var previousValue = inCondition;
        inCondition = value;
        return previousValue;
    }

    int lineOf(SourceSpan span) {
        return source.lineOf(span.start());
    }

    /// Returns whether the current token is the first token of its line.
    boolean currentStartsLine() {
        return position == 0
                || source.lineOf(previous().span().end()) < lineOf(current().span());
    }

    /// Skips the rest of an erroneous statement (design 8.2): to after a `;` outside any block it opened, to before a
    /// `}` that closes an enclosing block, or to before a keyword that starts a statement at the beginning of
    /// a line. After an unterminated string it resumes at the start of the next line.
    void skipToStatementEnd() {
        var braceDepth = 0;
        while (!at(TokenKind.END_OF_FILE) && !isRecoveryPoint(braceDepth)) {
            var kind = advance().kind();
            braceDepth += braceChange(kind);
            if (braceDepth == 0 && kind == TokenKind.SEMICOLON) {
                break;
            }
        }
    }

    /// Returns whether recovery stops before the current token, `braceDepth` braces deep in the skipped text.
    private boolean isRecoveryPoint(int braceDepth) {
        var token = current();
        if (unterminatedStringLine > 0 && lineOf(token.span()) > unterminatedStringLine) {
            return true;
        }
        if (braceDepth != 0) {
            return false;
        }
        return token.kind() == TokenKind.RIGHT_BRACE
                || (STATEMENT_KEYWORDS.contains(token.kind()) && currentStartsLine());
    }

    /// Expects the `}` that closes a block; a missing one is reported once per position, however many blocks it
    /// leaves unclosed.
    Token expectClosingBrace() {
        if (at(TokenKind.RIGHT_BRACE)) {
            return advance();
        }
        if (position != missingClosingBraceAt) {
            missingClosingBraceAt = position;
            reportExpected(TokenKind.RIGHT_BRACE);
        }
        return current();
    }

    /// Returns whether the current token is `fn`, not that of a lambda, `coroutine`, `struct`, `enum`, `on` or
    /// `export` in the first column of a line. A block missing its `}` ends there, so that the declaration is
    /// parsed as the next top-level item (design 8.2); an indented `fn` is a function declared inside a block.
    boolean atDeclarationInFirstColumn() {
        var token = current();
        var startsDeclaration = (token.kind() == TokenKind.FN_KEYWORD && peek(1).kind() != TokenKind.LEFT_PARENTHESIS)
                || token.kind() == TokenKind.COROUTINE_KEYWORD
                || token.kind() == TokenKind.STRUCT_KEYWORD
                || token.kind() == TokenKind.ENUM_KEYWORD
                || token.kind() == TokenKind.ON_KEYWORD
                || token.kind() == TokenKind.EXPORT_KEYWORD;
        return startsDeclaration && source.columnOf(token.span().start()) == 1;
    }

    /// After a syntax error in a function header: skips to the body's `{`, or to the start of a line that starts a
    /// declaration, whichever comes first.
    void skipToFunctionBody() {
        while (!at(TokenKind.END_OF_FILE) && !at(TokenKind.LEFT_BRACE) && !startsDeclarationLine()) {
            advance();
        }
    }

    private boolean startsDeclarationLine() {
        return DECLARATION_KEYWORDS.contains(currentKind()) && currentStartsLine();
    }

    /// Skips a function or type declared where none is allowed: its header, then its body by matching braces.
    void skipBracedDeclaration() {
        while (!at(TokenKind.END_OF_FILE) && !at(TokenKind.LEFT_BRACE) && !at(TokenKind.RIGHT_BRACE)) {
            advance();
        }
        var depth = 0;
        while (at(TokenKind.LEFT_BRACE) || (depth > 0 && !at(TokenKind.END_OF_FILE))) {
            depth += braceChange(advance().kind());
            if (depth == 0) {
                return;
            }
        }
    }

    /// After a syntax error inside the body of a declaration, after its `{`: skips to after the `}` that closes the
    /// body by matching braces, or to before a declaration in the first column of a line (see
    /// [#atDeclarationInFirstColumn()]).
    void skipRestOfBody() {
        var depth = 1;
        while (!at(TokenKind.END_OF_FILE) && !atDeclarationInFirstColumn()) {
            depth += braceChange(advance().kind());
            if (depth == 0) {
                return;
            }
        }
    }

    /// After the nesting limit was exceeded: skips the rest of the top-level item that started at `itemStart`, by
    /// counting brackets iteratively rather than parsing, and resumes normal parsing after it.
    void skipAbandonedItem(int itemStart) {
        var depth = 0;
        for (var index = itemStart; index < position; index++) {
            depth += bracketChange(tokens.get(index).kind());
        }
        while (!at(TokenKind.END_OF_FILE) && depth >= 0) {
            var kind = advance().kind();
            depth += bracketChange(kind);
            var closedTheItem = depth == 0 && kind == TokenKind.RIGHT_BRACE;
            if (closedTheItem && at(TokenKind.SEMICOLON)) {
                advance();
            }
            if (closedTheItem || (depth <= 0 && kind == TokenKind.SEMICOLON)) {
                break;
            }
        }
        abandoned = false;
        statementHasError = false;
        unterminatedStringLine = 0;
        nestingDepth = 0;
        deepestNesting = 0;
    }

    private static int braceChange(TokenKind kind) {
        return switch (kind) {
            case LEFT_BRACE -> 1;
            case RIGHT_BRACE -> -1;
            default -> 0;
        };
    }

    private static int bracketChange(TokenKind kind) {
        return switch (kind) {
            case LEFT_BRACE, LEFT_PARENTHESIS -> 1;
            case RIGHT_BRACE, RIGHT_PARENTHESIS -> -1;
            default -> 0;
        };
    }

    /// Marks the statement as erroneous because of a token the lexer already reported, and remembers the line of an
    /// unterminated string so that recovery can resume on the next line.
    private void noteBadToken(Token badToken) {
        statementHasError = true;
        if (badToken.isUnterminatedString()) {
            unterminatedStringLine = source.lineOf(badToken.span().start());
        }
    }

    /// The error state of a statement, saved while a nested statement is parsed.
    record StatementState(boolean hadError, int unterminatedStringLine) {}
}
