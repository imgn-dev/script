package be.imgn.script.internal.syntax;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Diagnostic;
import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.syntax.Expression.BinaryExpression;
import be.imgn.script.internal.syntax.Statement.ExpressionStatement;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ParserTest {

    private List<Diagnostic> diagnostics = List.of();

    @ParameterizedTest
    @CsvSource(
            delimiterString = " ~ ",
            value = {
                "1 + 2 * 3 ~ (1 + (2 * 3))",
                "1 * 2 + 3 ~ ((1 * 2) + 3)",
                "1 - 2 - 3 ~ ((1 - 2) - 3)",
                "8 / 4 / 2 ~ ((8 / 4) / 2)",
                "7 % 3 * 2 ~ ((7 % 3) * 2)",
                "(1 + 2) * 3 ~ ([(1 + 2)] * 3)",
                "a || b && c ~ (a || (b && c))",
                "a && b || c ~ ((a && b) || c)",
                "a == b && c != d ~ ((a == b) && (c != d))",
                "1 < 2 == true ~ ((1 < 2) == true)",
                "a == b < c ~ (a == (b < c))",
                "1 + 2 < 3 * 4 ~ ((1 + 2) < (3 * 4))",
                "!a && b ~ ((!a) && b)",
                "- -1 ~ (--1)",
                "-x * 2 ~ ((-x) * 2)",
                "!!true ~ (!(!true))",
                "print(1, 2) ~ print(1, 2)",
                "print(1,) ~ print(1)",
                "(print)(1) ~ [print](1)",
                "f()() ~ f()()"
            })
    void expressionsFollowThePrecedenceTable(String source, String expectedTree) {
        assertThat(SyntaxPrinter.print(parseExpression(source))).isEqualTo(expectedTree);
        assertThat(diagnostics).isEmpty();
    }

    @ParameterizedTest
    @CsvSource(
            delimiterString = " ~ ",
            value = {
                "-2147483648 ~ -2147483648",
                "- 2147483648 ~ -2147483648",
                "-0x80000000 ~ -2147483648",
                "-0xFFFFFFFF ~ 1",
                "-5 ~ -5"
            })
    void aMinusDirectlyBeforeAnIntegerLiteralFormsANegativeLiteral(String source, String expectedTree) {
        assertThat(SyntaxPrinter.print(parseExpression(source))).isEqualTo(expectedTree);
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void aLiteralFollowedByACallIsNotFoldedIntoANegativeLiteral() {
        assertThat(SyntaxPrinter.print(parseExpression("-1(2)"))).isEqualTo("(-1(2))");
    }

    @Test
    void anUnterminatedStringDoesNotHideErrorsOnTheNextLine() {
        parse("print(\"abc);\nprint(missing + true);\nprint(2 + );");

        assertThat(diagnostics).extracting(Diagnostic::code).containsExactly("E0002", "E0101");
    }

    @Test
    void theMinimumMagnitudeIsOutOfRangeWhenNotDirectlyNegated() {
        parse("print(-(2147483648));\nprint(x - 2147483648);");

        assertThat(diagnostics).extracting(Diagnostic::code).containsExactly("E0104", "E0104");
    }

    @Test
    void operatorNodesKeepTheSpanOfTheirOperator() {
        var binary = (BinaryExpression) parseExpression("10 +\n 2");

        assertThat(binary.operatorSpan()).isEqualTo(new SourceSpan(3, 4));
        assertThat(binary.span()).isEqualTo(new SourceSpan(0, 7));
    }

    @Test
    void chainedComparisonsAreReportedOnce() {
        parse("print(1 < 2 < 3);\nprint(a == b != c);");

        assertThat(diagnostics).extracting(Diagnostic::code).containsExactly("E0103", "E0103");
        assertThat(diagnostics.getFirst().location().column()).isEqualTo(13);
    }

    @Test
    void aMissingExpressionIsReportedAtTheTokenFound() {
        parse("print(1 + );");

        assertThat(diagnostics).extracting(Diagnostic::message).containsExactly("expected an expression, found ')'");
        assertThat(diagnostics.getFirst().location().column()).isEqualTo(11);
    }

    @Test
    void aMissingTokenIsReportedAtTheEndOfThePreviousToken() {
        parse("print(1\n;");

        assertThat(diagnostics).extracting(Diagnostic::message).containsExactly("expected ')', found ';'");
        assertThat(diagnostics.getFirst().location().line()).isEqualTo(1);
        assertThat(diagnostics.getFirst().location().column()).isEqualTo(8);
    }

    @Test
    void aMissingSemicolonBeforeANewLineDoesNotSwallowTheNextStatement() {
        var module = parse("print(1)\nprint(2 +);");

        assertThat(diagnostics)
                .extracting(Diagnostic::message)
                .containsExactly("expected ';', found identifier 'print'", "expected an expression, found ')'");
        assertThat(module.statements()).hasSize(1);
    }

    @Test
    void recoveryReportsOneErrorPerStatement() {
        var module = parse("print(1 + );\nprint(2 3);\n;\nprint(4);");

        assertThat(diagnostics).extracting(Diagnostic::code).containsExactly("E0101", "E0102", "E0101");
        assertThat(module.statements()).hasSize(1);
    }

    @Test
    void aLexicalErrorSilencesTheParserForItsStatement() {
        parse("print(1 #);\nprint(\"abc);\nprint(2 + 0x);\nprint(3);");

        assertThat(diagnostics).extracting(Diagnostic::code).containsExactly("E0001", "E0002", "E0007");
    }

    @Test
    void laterOperatorsAndKeywordsAreSyntaxErrors() {
        parse("print(1 & 2);\nlet x = 1;\nprint(_);");

        assertThat(diagnostics)
                .extracting(Diagnostic::message)
                .containsExactly(
                        "expected ')', found '&'",
                        "expected an expression, found 'let'",
                        "expected an expression, found '_'");
    }

    @Test
    void aMissingExpressionAtTheEndOfTheFileIsReportedThere() {
        parse("print(1 +");

        assertThat(diagnostics)
                .extracting(Diagnostic::message)
                .containsExactly("expected an expression, found end of file");
    }

    private Expression parseExpression(String expressionSource) {
        var module = parse(expressionSource + ";");
        assertThat(module.statements()).hasSize(1);
        return ((ExpressionStatement) module.statements().getFirst()).expression();
    }

    private ModuleSyntax parse(String text) {
        var source = new SourceText("test.script", text);
        var bag = new DiagnosticBag(source);
        var module = Parser.parse(source, Lexer.tokenize(source, bag), bag);
        diagnostics = bag.diagnostics();
        return module;
    }
}
