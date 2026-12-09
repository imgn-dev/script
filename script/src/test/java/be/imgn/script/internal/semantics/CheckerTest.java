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
                "true || false ~ BOOL_OR ~ bool",
                "1 & 2 ~ I32_BIT_AND ~ i32",
                "1 | 2 ~ I32_BIT_OR ~ i32",
                "1 ^ 2 ~ I32_BIT_XOR ~ i32",
                "1 << 2 ~ I32_SHIFT_LEFT ~ i32",
                "1 >> 2 ~ I32_SHIFT_RIGHT ~ i32",
                "1 >>> 2 ~ I32_SHIFT_RIGHT_UNSIGNED ~ i32",
                "\"a\" < \"b\" ~ STRING_LESS ~ bool",
                "\"a\" >= \"b\" ~ STRING_GREATER_OR_EQUAL ~ bool"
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
                "\"a\" < 1 ~ operator '<' cannot be applied to 'string' and 'i32'",
                "true & false ~ operator '&' cannot be applied to 'bool' and 'bool'",
                "1.0 << 1 ~ operator '<<' cannot be applied to 'f32' and 'i32'",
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
    void anOperandWithoutAValueIsReportedOnce() {
        check("print(print(1) == print(2));");

        assertThat(diagnostics).extracting(Diagnostic::message).containsExactly("this expression produces no value");
        assertThat(diagnostics.getFirst().location().column()).isEqualTo(7);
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

    @Test
    void aVariableIsVisibleFromTheEndOfItsDeclarationToTheEndOfItsBlock() {
        check("{ let x = 1; { let x = x + 1; print(x); } print(x); }\n{ print(x); }");

        assertThat(diagnostics).extracting(Diagnostic::message).containsExactly("unknown name 'x'");
    }

    @Test
    void aVariableTakesItsInitialisersTypeOrItsAnnotation() {
        var module = check("{ let a = 1.5; let b: string = \"s\"; }");

        assertThat(diagnostics).isEmpty();
        var block = ((BoundStatement.BlockStatement) module.statements().getFirst()).block();
        assertThat(block.statements())
                .extracting(statement -> ((BoundStatement.VariableDeclaration) statement)
                        .variable()
                        .type())
                .containsExactly(BuiltinType.F32, BuiltinType.STRING);
    }

    @ParameterizedTest
    @CsvSource(
            delimiterString = " ~ ",
            quoteCharacter = '|',
            value = {
                "{ let x: i32 = 1.0; } ~ expected a value of type 'i32', found 'f32'",
                "{ let x: vec = 1; } ~ unknown type 'vec'",
                "{ let x: vec2 = 1; } ~ 'vec2' is a built-in name that is not supported yet",
                "{ let x = print(1); } ~ this expression produces no value",
                "{ let x = 1; let x = 2; } ~ 'x' is already defined in this scope",
                "{ let math = 1; } ~ 'math' is a built-in name and cannot be redefined",
                "{ let x = 1; x = 2; } ~ cannot assign to 'x' because it is a 'let' variable",
                "{ var x = 1; x = 2.0; } ~ expected a value of type 'i32', found 'f32'",
                "{ var x = 1; x += 2.0; } ~ operator '+=' cannot be applied to 'i32' and 'f32'",
                "{ y = 1; } ~ unknown name 'y'",
                "{ print = 1; } ~ cannot assign to 'print' because it is a function",
                "if 1 { } ~ expected a value of type 'bool', found 'i32'",
                "while \"x\" { } ~ expected a value of type 'bool', found 'string'",
                "print(if true { 1 }); ~ 'if' used as a value needs an 'else' branch",
                "print(if true { 1 } else { \"a\" }); ~ 'if' branches have different types: 'i32' and 'string'",
                "{ let v = 1 + { print(1); }; } ~ this expression produces no value",
                "{ 1 } ~ expression result is unused",
                "let x = 1; ~ module variables are not supported yet; use 'const' for a constant, or declare 'x'"
                        + " inside a block or function",
                "print(i32); ~ 'i32' is a type, not a value",
                "print(None); ~ 'None' is a built-in name that is not supported yet",
                "Some(1); ~ 'Some' is a built-in name that is not supported yet"
            })
    void misusesOfVariablesAndControlFlowHaveTheirOwnDiagnostic(String source, String message) {
        check(source);

        assertThat(diagnostics).extracting(Diagnostic::message).containsExactly(message);
    }

    @Test
    void anErroneousVariableSilencesItsUses() {
        check("{ let x = unknown; print(x + 1); var y = x; y = 2; }\nlet z = 1;\nprint(z);");

        assertThat(diagnostics).extracting(Diagnostic::code).containsExactly("E0201", "E0224");
    }

    @Test
    void anIfCompletesNormallyUnlessEveryBranchCannot() {
        var module = check("while true { }\nif true { while true { } } else { print(1); }");

        assertThat(module.statements())
                .extracting(BoundStatement::completesNormally)
                .containsExactly(false, true);
    }

    private BoundExpression printedExpression(String expression) {
        var module = check("print(" + expression + ");");
        var statement = (BoundStatement.ExpressionStatement) module.statements().getFirst();
        return ((BoundExpression.Print) statement.expression()).argument();
    }

    @Test
    void functionsAreDeclaredBeforeAnyCodeIsBound() {
        var module = check("""
                print(isEven(4));
                fn isEven(n: i32) -> bool { if n == 0 { return true; } return isOdd(n - 1); }
                fn isOdd(n: i32) -> bool { if n == 0 { return false; } return isEven(n - 1); }
                """);

        assertThat(diagnostics).isEmpty();
        assertThat(module.functions())
                .extracting(function -> function.symbol().name())
                .containsExactly("isEven", "isOdd");
        var print = (BoundExpression.Print)
                ((BoundStatement.ExpressionStatement) module.statements().getFirst()).expression();
        var call = (BoundExpression.Call) print.argument();
        assertThat(call.function()).isSameAs(module.functions().getFirst().symbol());
        assertThat(call.type()).isEqualTo(BuiltinType.BOOL);
    }

    @ParameterizedTest
    @CsvSource(
            delimiterString = " ~ ",
            quoteCharacter = '|',
            value = {
                "fn f() -> i32 { } ~ function 'f' must return a value of type 'i32' on every path",
                "fn f(c: bool) -> i32 { if c { return 1; } }"
                        + " ~ function 'f' must return a value of type 'i32' on every path",
                "fn f(c: bool) -> i32 { if c { 1 } else { return 2; } }"
                        + " ~ use 'return' to return a value from a function",
                "fn f() -> i32 { return; } ~ function 'f' returns a value of type 'i32', so 'return' needs one",
                "fn f() { return 1; } ~ function 'f' does not return a value, so 'return' cannot have one",
                "fn f(x: i32) { let x = 1; } ~ 'x' shadows a parameter",
                "fn f(x: i32) { if x > 0 { const x = 1; } } ~ 'x' shadows a parameter",
                "fn f(x: i32, x: f32) { } ~ 'x' is already defined in this scope",
                "fn print() { } ~ 'print' is a built-in name and cannot be redefined",
                "fn f() { } fn f() { } ~ 'f' is already defined in this scope",
                "fn f(x: i32) { } f(); ~ 'f' expects 1 argument but got 0",
                "fn f(x: i32) { } f(true); ~ expected a value of type 'i32', found 'bool'",
                "fn f() { } { let g = f; } ~ 'f' is a function and must be called",
                "fn f() { } f = 1; ~ cannot assign to 'f' because it is a function",
                "fn f(x: i32) { x = 1; } ~ cannot assign to 'x' because it is a parameter",
                "fn f(x: vec) { } ~ unknown type 'vec'",
                "fn f() -> i32 { 1 + 1; return 1; } ~ expression result is unused",
                "fn f() -> i32 { return 1; 2 } ~ unreachable code;;expression result is unused"
            })
    void misusesOfFunctionsHaveTheirOwnDiagnostic(String source, String messages) {
        check(source);

        assertThat(diagnostics).extracting(Diagnostic::message).containsExactly(messages.split(";;"));
    }

    @Test
    void topLevelConstantsAreFoldedBeforeAnyCodeAndEveryFunctionSeesThem() {
        var module = check("""
                fn f() -> i32 { return later; }
                const early = 2;
                print(early + f());
                const later = early * 10;
                """);

        assertThat(diagnostics).isEmpty();
        var function = module.functions().getFirst();
        var returned = (BoundStatement.Return) function.body().statements().getFirst();
        assertThat(returned.value())
                .isInstanceOfSatisfying(
                        BoundExpression.IntegerLiteral.class,
                        literal -> assertThat(literal.value()).isEqualTo(20));
        var print = (BoundExpression.Print)
                ((BoundStatement.ExpressionStatement) module.statements().get(1)).expression();
        var sum = (BoundExpression.Binary) print.argument();
        assertThat(sum.left())
                .isEqualTo(new BoundExpression.IntegerLiteral(2, sum.left().span()));
    }

    @Test
    void topLevelCodeCannotUseAConstantBeforeItsDeclarationEvenInABlock() {
        check("{\n    print(limit);\n}\nconst limit = 1;\n{\n    print(limit);\n}");

        assertThat(diagnostics).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.message()).isEqualTo("'limit' is used before its declaration");
            assertThat(diagnostic.location().line()).isEqualTo(2);
        });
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
