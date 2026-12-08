package be.imgn.script.internal.semantics;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Diagnostic;
import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.syntax.Lexer;
import be.imgn.script.internal.syntax.Parser;
import be.imgn.script.internal.syntax.SourceText;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class CheckerTest {

    private List<Diagnostic> diagnostics = List.of();

    @ParameterizedTest
    @CsvSource(
            delimiterString = " ~ ",
            value = {
                "1 + 2 ~ I32_ADD ~ i32",
                "1 % 2 ~ I32_REMAINDER ~ i32",
                "1.0 / 2.0 ~ F32_DIVIDE ~ f32",
                "\"a\" + \"b\" ~ STRING_CONCATENATE ~ string",
                "1 < 2 ~ I32_LESS ~ bool",
                "1.0 >= 2.0 ~ F32_GREATER_OR_EQUAL ~ bool",
                "1 == 2 ~ I32_EQUAL ~ bool",
                "1.0 != 2.0 ~ F32_NOT_EQUAL ~ bool",
                "true == false ~ BOOL_EQUAL ~ bool",
                "\"a\" != \"b\" ~ STRING_NOT_EQUAL ~ bool",
                "true && false ~ BOOL_AND ~ bool",
                "true || false ~ BOOL_OR ~ bool"
            })
    void binaryOperatorsResolveForTheirOperandTypes(String expression, String boundOperator, String resultType) {
        var printed = printedExpression(expression);

        assertThat(diagnostics).isEmpty();
        var binary = (BoundExpression.Binary) printed;
        assertThat(binary.operator().name()).isEqualTo(boundOperator);
        assertThat(binary.type().displayName()).isEqualTo(resultType);
    }

    @ParameterizedTest
    @CsvSource(
            delimiterString = " ~ ",
            value = {
                "1 + 1.0 ~ operator '+' cannot be applied to 'i32' and 'f32'",
                "\"a\" + 1 ~ operator '+' cannot be applied to 'string' and 'i32'",
                "\"a\" - \"b\" ~ operator '-' cannot be applied to 'string' and 'string'",
                "\"a\" < \"b\" ~ operator '<' cannot be applied to 'string' and 'string'",
                "true < false ~ operator '<' cannot be applied to 'bool' and 'bool'",
                "1 == true ~ operator '==' cannot be applied to 'i32' and 'bool'",
                "1 && 2 ~ operator '&&' cannot be applied to 'i32' and 'i32'",
                "true + true ~ operator '+' cannot be applied to 'bool' and 'bool'"
            })
    void binaryOperatorsOnOtherTypesAreErrors(String expression, String message) {
        check("print(" + expression + ");");

        assertThat(diagnostics).extracting(Diagnostic::message).containsExactly(message);
    }

    @Test
    void unaryOperatorsResolveForTheirOperandTypes() {
        assertThat(((BoundExpression.Unary) printedExpression("-(1)")).operator())
                .isEqualTo(BoundUnaryOperator.I32_NEGATE);
        assertThat(((BoundExpression.Unary) printedExpression("-(2.0)")).operator())
                .isEqualTo(BoundUnaryOperator.F32_NEGATE);
        assertThat(((BoundExpression.Unary) printedExpression("!true")).operator())
                .isEqualTo(BoundUnaryOperator.BOOL_NOT);
    }

    @Test
    void unaryOperatorsOnOtherTypesAreErrors() {
        check("print(-true);\nprint(!1);\nprint(-\"a\");");

        assertThat(diagnostics)
                .extracting(Diagnostic::message)
                .containsExactly(
                        "operator '-' cannot be applied to 'bool'",
                        "operator '!' cannot be applied to 'i32'",
                        "operator '-' cannot be applied to 'string'");
    }

    @Test
    void unitOperandsAreTypeErrors() {
        check("print(print(1) == print(2));");

        assertThat(diagnostics)
                .extracting(Diagnostic::message)
                .containsExactly("operator '==' cannot be applied to 'unit' and 'unit'");
    }

    @Test
    void eachMisuseOfPrintHasItsOwnDiagnostic() {
        check("print();\nprint(1, 2);\nprint(print(1));\nprint;\nprint + 1;\n1(2);\nprint(1)(2);\n1 + 2;");

        assertThat(diagnostics)
                .extracting(Diagnostic::code)
                .containsExactly("E0204", "E0204", "E0205", "E0207", "E0207", "E0208", "E0208", "E0206");
        assertThat(diagnostics.get(6).message()).isEqualTo("a value of type 'unit' cannot be called");
    }

    @Test
    void printCanBeCalledThroughParentheses() {
        check("(print)(1);");

        assertThat(diagnostics).isEmpty();
    }

    @Test
    void anErrorIsNeverReportedTwice() {
        check("print(unknown + 1);\nunknown + 1;\nprint(unknown);\nunknown(1);\nprint(-missing);\nprint(1 + (2 < x));");

        assertThat(diagnostics)
                .extracting(Diagnostic::message)
                .containsExactly(
                        "unknown name 'unknown'",
                        "unknown name 'unknown'",
                        "unknown name 'unknown'",
                        "unknown name 'unknown'",
                        "unknown name 'missing'",
                        "unknown name 'x'");
    }

    private BoundExpression printedExpression(String expression) {
        var module = check("print(" + expression + ");");
        var statement = (BoundStatement.ExpressionStatement) module.statements().getFirst();
        return ((BoundExpression.Print) statement.expression()).argument();
    }

    private BoundModule check(String text) {
        var source = new SourceText("test.script", text);
        var bag = new DiagnosticBag(source);
        var syntax = Parser.parse(source, Lexer.tokenize(source, bag), bag);
        var module = Checker.check(syntax, "test", bag);
        diagnostics = bag.diagnostics();
        return module;
    }
}
