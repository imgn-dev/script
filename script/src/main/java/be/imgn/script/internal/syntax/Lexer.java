package be.imgn.script.internal.syntax;

import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.diagnostics.DiagnosticCode;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/// Turns a source text into tokens (`docs/language/03-lexical-structure.md` 3), reporting lexical errors and
/// continuing after them.
///
/// The token list always ends with [TokenKind#END_OF_FILE]. A malformed token becomes a [TokenKind#BAD_TOKEN] with
/// exactly one diagnostic; the parser does not report anything more about it.
public final class Lexer {

    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

    private static final Map<String, TokenKind> KEYWORDS_BY_TEXT = Arrays.stream(TokenKind.values())
            .filter(kind -> kind.category() == TokenCategory.KEYWORD)
            .collect(Collectors.toUnmodifiableMap(Lexer::fixedTextOf, Function.identity()));

    /// The symbols, longest first, so that matching the first one that fits finds the longest symbol (`>>>=` before
    /// `>>`). The underscore is lexed as a word.
    private static final List<TokenKind> SYMBOLS_LONGEST_FIRST = Arrays.stream(TokenKind.values())
            .filter(kind -> kind.category() == TokenCategory.SYMBOL && kind != TokenKind.UNDERSCORE)
            .sorted(Comparator.comparingInt(
                            (TokenKind kind) -> fixedTextOf(kind).length())
                    .reversed())
            .toList();

    private final LexerCursor cursor;
    private final DiagnosticBag diagnostics;
    private final NumberLiteralScanner numberScanner;
    private final StringLiteralScanner stringScanner;

    /// The interpolations open at the current position, innermost first (design 6.5).
    private final ArrayDeque<Interpolation> interpolations = new ArrayDeque<>();

    /// Where the spans of the comments go, in source order, for the editor API (milestone 9 design 6); `null` when
    /// compiling, which needs none.
    private final @Nullable List<SourceSpan> comments;

    private Lexer(SourceText source, DiagnosticBag diagnostics, @Nullable List<SourceSpan> comments) {
        this.cursor = new LexerCursor(source.text());
        this.diagnostics = diagnostics;
        this.numberScanner = new NumberLiteralScanner(cursor, diagnostics);
        this.stringScanner = new StringLiteralScanner(cursor, diagnostics);
        this.comments = comments;
    }

    /// Returns whether `word` is a reserved keyword of the language.
    public static boolean isKeyword(String word) {
        return KEYWORDS_BY_TEXT.containsKey(word);
    }

    /// Returns whether `word` has the form of an identifier of the language: ASCII letters, digits and `_`, not
    /// starting with a digit. A keyword has that form too.
    public static boolean isIdentifier(String word) {
        return IDENTIFIER.matcher(word).matches();
    }

    /// Returns the tokens of `source`, ending with [TokenKind#END_OF_FILE], and reports lexical errors to
    /// `diagnostics`.
    public static List<Token> tokenize(SourceText source, DiagnosticBag diagnostics) {
        return new Lexer(source, diagnostics, null).scanAllTokens();
    }

    /// Returns the tokens of `source` as [#tokenize(SourceText, DiagnosticBag)] does, and adds the span of each
    /// comment to `comments`, in source order; an unterminated block comment runs to the end of the text.
    public static List<Token> tokenizeKeepingComments(
            SourceText source, DiagnosticBag diagnostics, List<SourceSpan> comments) {
        return new Lexer(source, diagnostics, comments).scanAllTokens();
    }

    private List<Token> scanAllTokens() {
        var tokens = new ArrayList<Token>();
        skipTrivia();
        while (!cursor.atEnd() || !interpolations.isEmpty()) {
            var token = interpolationEndsWithLine() ? unterminatedInterpolation() : scanToken();
            trackInterpolations(token);
            tokens.add(token);
            skipTrivia();
        }
        tokens.add(new Token(TokenKind.END_OF_FILE, SourceSpan.emptyAt(cursor.position()), "", null));
        return tokens;
    }

    private Token scanToken() {
        var current = cursor.current();
        if (LexerCursor.isDecimalDigit(current)) {
            return numberScanner.scan();
        }
        if (LexerCursor.isAsciiLetter(current) || current == '_') {
            return scanWord();
        }
        if (current == '"' || closesInterpolation(current)) {
            return current == '"' ? stringScanner.scan() : stringScanner.scanAfterInterpolation();
        }
        var symbol = scanSymbol();
        return symbol != null ? symbol : scanUnexpectedCharacter();
    }

    /// A `}` closes the innermost interpolation unless it closes a brace opened inside it.
    private boolean closesInterpolation(char current) {
        var innermost = interpolations.peek();
        return current == '}' && innermost != null && innermost.braceDepth() == 0;
    }

    private boolean interpolationEndsWithLine() {
        return !interpolations.isEmpty() && (cursor.atEnd() || isLineBreak(cursor.current()));
    }

    /// Reports the interpolations still open at the end of a line, from the innermost one's `${`, and gives up on
    /// them: lexing goes on normally on the next line.
    private Token unterminatedInterpolation() {
        var innermost = interpolations.element();
        diagnostics.report(DiagnosticCode.UNTERMINATED_INTERPOLATION, cursor.spanFrom(innermost.start()));
        interpolations.clear();
        return new Token(
                TokenKind.BAD_TOKEN,
                SourceSpan.emptyAt(cursor.position()),
                "",
                LexicalProblem.UNTERMINATED_INTERPOLATION);
    }

    /// Opens, continues and closes interpolations as their string pieces go by, and counts the braces inside them.
    private void trackInterpolations(Token token) {
        switch (token.kind()) {
            case STRING_START ->
                interpolations.push(new Interpolation(token.span().end() - 2, 0));
            case STRING_MIDDLE -> {
                interpolations.pop();
                interpolations.push(new Interpolation(token.span().end() - 2, 0));
            }
            case STRING_END -> interpolations.pop();
            case LEFT_BRACE, RIGHT_BRACE -> {
                var innermost = interpolations.poll();
                if (innermost != null) {
                    var change = token.kind() == TokenKind.LEFT_BRACE ? 1 : -1;
                    interpolations.push(new Interpolation(innermost.start(), innermost.braceDepth() + change));
                }
            }
            default -> {
                if (token.isUnterminatedString()) {
                    // The rest of the line, open interpolations included, is lost.
                    interpolations.clear();
                }
            }
        }
    }

    /// Scans an identifier, a keyword or the wildcard `_`.
    private Token scanWord() {
        var start = cursor.position();
        while (LexerCursor.isWordCharacter(cursor.current())) {
            cursor.advance();
        }
        var text = cursor.textFrom(start);
        var keyword = KEYWORDS_BY_TEXT.get(text);
        TokenKind kind;
        if (keyword != null) {
            kind = keyword;
        } else if ("_".equals(text)) {
            kind = TokenKind.UNDERSCORE;
        } else {
            kind = TokenKind.IDENTIFIER;
        }
        return new Token(kind, cursor.spanFrom(start), text, null);
    }

    private @Nullable Token scanSymbol() {
        for (var symbol : SYMBOLS_LONGEST_FIRST) {
            var symbolText = fixedTextOf(symbol);
            if (cursor.startsWith(symbolText)) {
                var start = cursor.position();
                cursor.advance(symbolText.length());
                return new Token(symbol, cursor.spanFrom(start), symbolText, null);
            }
        }
        return null;
    }

    private Token scanUnexpectedCharacter() {
        var start = cursor.position();
        var codePoint = cursor.currentCodePoint();
        cursor.advance(Character.charCount(codePoint));
        diagnostics.report(DiagnosticCode.UNEXPECTED_CHARACTER, cursor.spanFrom(start), describeCharacter(codePoint));
        return new Token(TokenKind.BAD_TOKEN, cursor.spanFrom(start), cursor.textFrom(start), null);
    }

    /// Skips whitespace and comments. An unterminated block comment is reported and runs to the end of the text.
    private void skipTrivia() {
        while (true) {
            if (isWhitespace(cursor.current()) && !interpolationEndsWithLine()) {
                cursor.advance();
            } else if (cursor.startsWith("//")) {
                skipLineComment();
            } else if (cursor.startsWith("/*")) {
                skipBlockComment();
            } else {
                return;
            }
        }
    }

    private void skipLineComment() {
        var start = cursor.position();
        while (!cursor.atEnd() && cursor.current() != '\n' && cursor.current() != '\r') {
            cursor.advance();
        }
        keepComment(start);
    }

    private void skipBlockComment() {
        var start = cursor.position();
        cursor.advance(2);
        while (!cursor.startsWith("*/")) {
            if (cursor.atEnd()) {
                diagnostics.report(DiagnosticCode.UNTERMINATED_BLOCK_COMMENT, cursor.spanFrom(start));
                keepComment(start);
                return;
            }
            cursor.advance();
        }
        cursor.advance(2);
        keepComment(start);
    }

    private void keepComment(int start) {
        if (comments != null) {
            comments.add(cursor.spanFrom(start));
        }
    }

    private static boolean isWhitespace(char character) {
        return character == ' ' || character == '\t' || character == '\r' || character == '\n';
    }

    private static boolean isLineBreak(char character) {
        return character == '\n' || character == '\r';
    }

    /// Describes a character for a diagnostic: quoted if it is visible, as its code point (`U+0007`) otherwise.
    private static String describeCharacter(int codePoint) {
        if (isVisible(codePoint)) {
            return "'" + Character.toString(codePoint) + "'";
        }
        return String.format(Locale.ROOT, "U+%04X", codePoint);
    }

    private static boolean isVisible(int codePoint) {
        var type = Character.getType(codePoint);
        var isInvisibleType = type == Character.CONTROL
                || type == Character.FORMAT
                || type == Character.SURROGATE
                || type == Character.UNASSIGNED
                || type == Character.PRIVATE_USE;
        return !isInvisibleType && !Character.isWhitespace(codePoint) && !Character.isSpaceChar(codePoint);
    }

    private static String fixedTextOf(TokenKind kind) {
        var text = kind.fixedText();
        if (text == null) {
            throw new IllegalStateException("token kind without fixed text: " + kind);
        }
        return text;
    }

    /// An open interpolation: the position of its `${`, and the number of braces opened inside it and not yet closed.
    private record Interpolation(int start, int braceDepth) {}
}
