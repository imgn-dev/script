package be.imgn.script.internal.syntax;

import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Diagnostic;
import be.imgn.script.internal.diagnostics.DiagnosticBag;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class LexerTest {

    private List<Diagnostic> diagnostics = List.of();

    @Test
    void everySymbolIsLexedAsItsOwnKind() {
        for (var kind : TokenKind.values()) {
            var text = kind.fixedText();
            if (text != null) {
                var tokens = tokenize(text);
                assertThat(tokens).extracting(Token::kind).containsExactly(kind, TokenKind.END_OF_FILE);
                assertThat(diagnostics).isEmpty();
            }
        }
    }

    @Test
    void longestSymbolWins() {
        assertThat(kinds(">>>= >>> >> >= > ..= .. ."))
                .containsExactly(
                        TokenKind.GREATER_GREATER_GREATER_EQUAL,
                        TokenKind.GREATER_GREATER_GREATER,
                        TokenKind.GREATER_GREATER,
                        TokenKind.GREATER_EQUAL,
                        TokenKind.GREATER,
                        TokenKind.DOT_DOT_EQUAL,
                        TokenKind.DOT_DOT,
                        TokenKind.DOT,
                        TokenKind.END_OF_FILE);
    }

    @Test
    void wordsAreIdentifiersKeywordsOrTheWildcard() {
        assertThat(kinds("speed _ _hidden while const print2"))
                .containsExactly(
                        TokenKind.IDENTIFIER,
                        TokenKind.UNDERSCORE,
                        TokenKind.IDENTIFIER,
                        TokenKind.WHILE_KEYWORD,
                        TokenKind.CONST_KEYWORD,
                        TokenKind.IDENTIFIER,
                        TokenKind.END_OF_FILE);
    }

    @Test
    void tokensCarryTheirSpanAndText() {
        var tokens = tokenize("print(12);");

        assertThat(tokens.get(2).span()).isEqualTo(new SourceSpan(6, 8));
        assertThat(tokens.get(2).text()).isEqualTo("12");
        assertThat(tokens.getLast().span()).isEqualTo(SourceSpan.emptyAt(10));
    }

    @Test
    void anIntegerFollowedByTwoDotsIsARange() {
        assertThat(kinds("0..5"))
                .containsExactly(
                        TokenKind.INTEGER_LITERAL, TokenKind.DOT_DOT, TokenKind.INTEGER_LITERAL, TokenKind.END_OF_FILE);
    }

    @ParameterizedTest
    @CsvSource({
        "42, 42",
        "1_000_000, 1000000",
        "007, 7",
        "2147483647, 2147483647",
        "2147483648, 2147483648",
        "0x2A, 42",
        "0xFFFFFFFF, -1",
        "0x8000_0000, -2147483648",
        "0b1010, 10",
        "0b11111111111111111111111111111111, -1"
    })
    void integerLiteralsAreDecoded(String text, long expectedValue) {
        var token = tokenize(text).getFirst();

        assertThat(token.kind()).isEqualTo(TokenKind.INTEGER_LITERAL);
        assertThat(token.integerValue()).isEqualTo(expectedValue);
        assertThat(diagnostics).isEmpty();
    }

    /// An `i64` literal carries its magnitude, 2^63 as [Long#MIN_VALUE], which only a `-` before it makes valid.
    @ParameterizedTest
    @CsvSource({
        "0i64, 0",
        "5_000_000_000i64, 5000000000",
        "007i64, 7",
        "9223372036854775807i64, 9223372036854775807",
        "9223372036854775808i64, -9223372036854775808"
    })
    void i64LiteralsAreDecoded(String text, long expectedValue) {
        var tokens = tokenize(text);

        assertThat(tokens).extracting(Token::kind).containsExactly(TokenKind.I64_LITERAL, TokenKind.END_OF_FILE);
        assertThat(tokens.getFirst().integerValue()).isEqualTo(expectedValue);
        assertThat(diagnostics).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"9223372036854775809i64", "99999999999999999999i64", "0x1i64", "1.0i64", "1i64x", "1_i64"})
    void malformedOrOutOfRangeI64LiteralsAreOneBadTokenWithOneDiagnostic(String text) {
        var tokens = tokenize(text);

        assertThat(tokens).extracting(Token::kind).containsExactly(TokenKind.BAD_TOKEN, TokenKind.END_OF_FILE);
        assertThat(diagnostics).hasSize(1);
    }

    @ParameterizedTest
    @CsvSource({
        "1.5, 1.5",
        "0.1, 0.1",
        "1e3, 1000.0",
        "2.5E-2, 0.025",
        "1_000.000_5, 1000.0005",
        "16777217.0, 16777216.0",
        "1e-45, 1.4E-45",
        "1e-50, 0.0"
    })
    void floatLiteralsAreRoundedToTheNearestFloat(String text, float expectedValue) {
        var token = tokenize(text).getFirst();

        assertThat(token.kind()).isEqualTo(TokenKind.FLOAT_LITERAL);
        assertThat(token.floatValue()).isEqualTo(expectedValue);
        assertThat(diagnostics).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"1.", "1e", "1e+", "0x", "0x_FF", "0X1F", "1__0", "1_", "1abc", "0b102", "1.5_"})
    void malformedNumbersAreOneBadTokenWithOneDiagnostic(String text) {
        var tokens = tokenize(text);

        assertThat(tokens).extracting(Token::kind).containsExactly(TokenKind.BAD_TOKEN, TokenKind.END_OF_FILE);
        assertThat(codes()).containsExactly("E0007");
        assertThat(diagnostics.getFirst().message()).isEqualTo("malformed number literal '" + text + "'");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {"2147483649", "99999999999999999999", "0x1_0000_0000", "0b1_00000000000000000000000000000000"})
    void integerLiteralsBeyondTheirLimitAreTooLarge(String text) {
        var tokens = tokenize(text);

        assertThat(tokens.getFirst().kind()).isEqualTo(TokenKind.BAD_TOKEN);
        assertThat(codes()).containsExactly("E0008");
    }

    @Test
    void aFloatLiteralThatRoundsToInfinityIsOutOfRange() {
        tokenize("1e39");

        assertThat(codes()).containsExactly("E0009");
    }

    @Test
    void stringEscapesAreDecoded() {
        var token = tokenize("\"a\\n\\r\\t\\\\\\\"\\$\\0\\u{41}\\u{1F600}\"").getFirst();

        assertThat(token.kind()).isEqualTo(TokenKind.STRING_LITERAL);
        assertThat(token.stringValue()).isEqualTo("a\n\r\t\\\"$\0A\uD83D\uDE00");
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "\"\\q\" | E0004 | invalid escape sequence '\\q'",
                "\"\\u{}\" | E0005 | invalid unicode escape '\\u{}'",
                "\"\\u{1234567}\" | E0005 | invalid unicode escape '\\u{1234567}'",
                "\"\\u{D800}\" | E0005 | invalid unicode escape '\\u{D800}'",
                "\"\\u{110000}\" | E0005 | invalid unicode escape '\\u{110000}'",
                "\"\\u{41\" | E0005 | invalid unicode escape '\\u{41'",
                "\"\\u41\" | E0005 | invalid unicode escape '\\u'"
            })
    void invalidStringContentIsReportedOnceAndTheStringStillEnds(String text, String code, String message) {
        var tokens = tokenize(text + " 1");

        assertThat(tokens)
                .extracting(Token::kind)
                .containsExactly(TokenKind.BAD_TOKEN, TokenKind.INTEGER_LITERAL, TokenKind.END_OF_FILE);
        assertThat(codes()).containsExactly(code);
        assertThat(diagnostics.getFirst().message()).isEqualTo(message);
    }

    @Test
    void anUnterminatedStringEndsAtTheEndOfItsLine() {
        var tokens = tokenize("print(\"abc);\nprint(1);");

        assertThat(codes()).containsExactly("E0002");
        assertThat(requireNonNull(diagnostics.getFirst().location()).line()).isEqualTo(1);
        assertThat(tokens.get(2).kind()).isEqualTo(TokenKind.BAD_TOKEN);
        assertThat(tokens.get(3).text()).isEqualTo("print");
    }

    @Test
    void commentsAreSkippedAndBlockCommentsDoNotNest() {
        assertThat(kinds("1 // two\n/* three /* four */ 5 */"))
                .containsExactly(
                        TokenKind.INTEGER_LITERAL,
                        TokenKind.INTEGER_LITERAL,
                        TokenKind.STAR,
                        TokenKind.SLASH,
                        TokenKind.END_OF_FILE);
    }

    @Test
    void anUnterminatedBlockCommentIsReportedAtItsStart() {
        tokenize("1\n/* never closed");

        assertThat(codes()).containsExactly("E0003");
        assertThat(requireNonNull(diagnostics.getFirst().location()).line()).isEqualTo(2);
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {"# | unexpected character '#'", "é | unexpected character 'é'"})
    void unexpectedCharactersAreDescribedReadably(String text, String message) {
        var tokens = tokenize(text + "1");

        assertThat(tokens)
                .extracting(Token::kind)
                .containsExactly(TokenKind.BAD_TOKEN, TokenKind.INTEGER_LITERAL, TokenKind.END_OF_FILE);
        assertThat(diagnostics).extracting(Diagnostic::message).containsExactly(message);
    }

    @Test
    void anInvisibleCharacterIsDescribedByItsCodePoint() {
        tokenize("\u0007");

        assertThat(diagnostics).extracting(Diagnostic::message).containsExactly("unexpected character U+0007");
    }

    @Test
    void aCharacterOutsideTheBasicPlaneIsOneUnexpectedCharacter() {
        var tokens = tokenize("\uD83D\uDE00");

        assertThat(tokens.getFirst().text()).isEqualTo("\uD83D\uDE00");
        assertThat(codes()).containsExactly("E0001");
    }

    @Test
    void lexingContinuesAfterErrors() {
        assertThat(kinds("# 1 @ 2"))
                .containsExactly(
                        TokenKind.BAD_TOKEN,
                        TokenKind.INTEGER_LITERAL,
                        TokenKind.BAD_TOKEN,
                        TokenKind.INTEGER_LITERAL,
                        TokenKind.END_OF_FILE);
        assertThat(codes()).containsExactly("E0001", "E0001");
    }

    @Test
    void anInterpolatedStringIsSplitIntoPiecesAroundTheTokensOfItsParts() {
        var tokens = tokenize("\"hp: ${hp}/${max}!\"");

        assertThat(tokens)
                .extracting(Token::kind)
                .containsExactly(
                        TokenKind.STRING_START,
                        TokenKind.IDENTIFIER,
                        TokenKind.STRING_MIDDLE,
                        TokenKind.IDENTIFIER,
                        TokenKind.STRING_END,
                        TokenKind.END_OF_FILE);
        assertThat(tokens.get(0).stringValue()).isEqualTo("hp: ");
        assertThat(tokens.get(2).stringValue()).isEqualTo("/");
        assertThat(tokens.get(4).stringValue()).isEqualTo("!");
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void interpolationsNestAndBracesInsideThemDoNotCloseThem() {
        var tokens = tokenize("\"a${ \"b${ { 1 } }c\" }d\"");

        assertThat(tokens)
                .extracting(Token::kind)
                .containsExactly(
                        TokenKind.STRING_START,
                        TokenKind.STRING_START,
                        TokenKind.LEFT_BRACE,
                        TokenKind.INTEGER_LITERAL,
                        TokenKind.RIGHT_BRACE,
                        TokenKind.STRING_END,
                        TokenKind.STRING_END,
                        TokenKind.END_OF_FILE);
        assertThat(tokens)
                .filteredOn(token -> token.value() instanceof String)
                .extracting(Token::stringValue)
                .containsExactly("a", "b", "c", "d");
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void anEscapedDollarOrADollarWithoutBraceIsText() {
        var tokens = tokenize("\"\\${x} $x $\"");

        assertThat(tokens).extracting(Token::kind).containsExactly(TokenKind.STRING_LITERAL, TokenKind.END_OF_FILE);
        assertThat(tokens.getFirst().stringValue()).isEqualTo("${x} $x $");
    }

    @Test
    void aLineEndingInsideAnInterpolationIsReportedAtItsStartAndTheNextLineIsLexedNormally() {
        var tokens = tokenize("print(\"a ${ x + \nprint(\"}\");");

        assertThat(codes()).containsExactly("E0011");
        assertThat(requireNonNull(diagnostics.getFirst().location()).line()).isEqualTo(1);
        assertThat(diagnostics.getFirst().location().column()).isEqualTo(10);
        assertThat(tokens)
                .extracting(Token::kind)
                .containsExactly(
                        TokenKind.IDENTIFIER,
                        TokenKind.LEFT_PARENTHESIS,
                        TokenKind.STRING_START,
                        TokenKind.IDENTIFIER,
                        TokenKind.PLUS,
                        TokenKind.BAD_TOKEN,
                        TokenKind.IDENTIFIER,
                        TokenKind.LEFT_PARENTHESIS,
                        TokenKind.STRING_LITERAL,
                        TokenKind.RIGHT_PARENTHESIS,
                        TokenKind.SEMICOLON,
                        TokenKind.END_OF_FILE);
    }

    @Test
    void anInterpolationOpenAtTheEndOfTheTextIsUnterminated() {
        assertThat(kinds("\"${")).containsExactly(TokenKind.STRING_START, TokenKind.BAD_TOKEN, TokenKind.END_OF_FILE);
        assertThat(codes()).containsExactly("E0011");
    }

    @Test
    void anUnterminatedStringInsideAnInterpolationIsReportedOnce() {
        var tokens = tokenize("\"${ \"abc }\n1");

        assertThat(codes()).containsExactly("E0002");
        assertThat(tokens)
                .extracting(Token::kind)
                .containsExactly(
                        TokenKind.STRING_START, TokenKind.BAD_TOKEN, TokenKind.INTEGER_LITERAL, TokenKind.END_OF_FILE);
    }

    @Test
    void eachPieceOfAnInterpolatedStringHasTheLengthLimitOfALiteral() {
        var piece = "x".repeat(40_000);
        assertThat(kinds("\"" + piece + "${1}" + piece + "\"")).contains(TokenKind.STRING_END);
        assertThat(codes()).isEmpty();

        var tokens = tokenize("\"" + piece + piece + "${1}\"");

        assertThat(codes()).containsExactly("E0010");
        assertThat(tokens.getFirst().kind()).isEqualTo(TokenKind.STRING_START);
        assertThat(tokens.getFirst().value()).isNull();
    }

    private List<Token> tokenize(String text) {
        var source = new SourceText("test.script", text);
        var bag = new DiagnosticBag(source);
        var tokens = Lexer.tokenize(source, bag);
        diagnostics = bag.diagnostics();
        return tokens;
    }

    private List<TokenKind> kinds(String text) {
        return tokenize(text).stream().map(Token::kind).toList();
    }

    private List<String> codes() {
        return diagnostics.stream().map(Diagnostic::code).toList();
    }
}
