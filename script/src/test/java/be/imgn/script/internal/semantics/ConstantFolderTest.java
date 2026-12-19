package be.imgn.script.internal.semantics;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Diagnostic;
import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.syntax.Lexer;
import be.imgn.script.internal.syntax.Parser;
import be.imgn.script.internal.syntax.SourceSpan;
import be.imgn.script.internal.syntax.SourceText;
import be.imgn.script.internal.vm.GlobalScope;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ConstantFolderTest {

    private static final SourceSpan SPAN = SourceSpan.emptyAt(0);

    private List<Diagnostic> diagnostics = List.of();
    private int operations;
    private long remainingBudget;

    @ParameterizedTest
    @CsvSource(
            delimiterString = " ~ ",
            quoteCharacter = '|',
            value = {
                "6 * 7 ~ 42",
                "1 - 2 ~ -1",
                "2147483646 + 1 ~ 2147483647",
                "-2147483647 - 1 ~ -2147483648",
                "1073741823 * 2 ~ 2147483646",
                "-1073741824 * 2 ~ -2147483648",
                "-7 / 2 ~ -3",
                "-7 % 2 ~ -1",
                "(-2147483647 - 1) / 1 ~ -2147483648",
                "(-2147483647 - 1) % -1 ~ 0",
                "-(-2147483647) ~ 2147483647",
                "1 < 2 ~ true",
                "2 <= 1 ~ false",
                "2 > 1 ~ true",
                "1 >= 1 ~ true",
                "1 == 2 ~ false",
                "1 != 2 ~ true",
                "1.0 / 3.0 ~ 0.33333334",
                "1.0 / 0.0 ~ Infinity",
                "-1.0 / 0.0 ~ -Infinity",
                "0.0 / 0.0 ~ NaN",
                "-0.0 ~ -0.0",
                "0.0 * -1.0 ~ -0.0",
                "7.5 % -2.0 ~ 1.5",
                "-(2.5 - 0.5) ~ -2.0",
                "0.0 / 0.0 == 0.0 / 0.0 ~ false",
                "0.0 / 0.0 != 0.0 / 0.0 ~ true",
                "0.0 / 0.0 < 1.0 ~ false",
                "0.0 / 0.0 >= 1.0 ~ false",
                "-0.0 == 0.0 ~ true",
                "1.5 > 1.25 ~ true",
                "\"ab\" + \"c\" ~ abc",
                "\"ab\" == \"a\" + \"b\" ~ true",
                "\"ab\" != \"ab\" ~ false",
                "true && false ~ false",
                "false || true ~ true",
                "!true ~ false",
                "true == false ~ false",
                "true != false ~ true",
                "false && 1 / 0 == 0 ~ false",
                "true || 1 % 0 == 0 ~ true",
                "12 & 10 ~ 8",
                "12 | 10 ~ 14",
                "12 ^ 10 ~ 6",
                "~5 ~ -6",
                "1 << 33 ~ 2",
                "-16 >> 2 ~ -4",
                "-16 >>> 28 ~ 15",
                "\"Z\" < \"a\" ~ true",
                "\"b\" <= \"abc\" ~ false",
                "\"pear\" > \"peach\" ~ true",
                "\"\" >= \"\" ~ true",
                "i32(-2.75) ~ -2",
                "i32(1.0e10) ~ 2147483647",
                "i32(0.0 / 0.0) ~ 0",
                "i32(-1.0 / 0.0) ~ -2147483648",
                "f32(16777217) ~ 1.6777216E7",
                "i32(7) ~ 7",
                "string(-0.0) ~ -0.0",
                "string(1.0 / 0.0) ~ Infinity",
                "string(12) + string(false) ~ 12false",
                "string(\"s\") ~ s",
                "i32.max - 1 + 1 == i32.max ~ true",
                "f32.epsilon ~ 1.1920929E-7",
                "\"a${1 + 1}b${true}${0.5}\" ~ a2btrue0.5",
                "\"${\"x\" + \"y\"}\" ~ xy"
            })
    void everyOperatorFoldsWithItsRunTimeSemantics(String expression, String expectedValue) {
        var value = fold(expression);

        assertThat(diagnostics).isEmpty();
        assertThat(String.valueOf(value)).isEqualTo(expectedValue);
    }

    @ParameterizedTest
    @CsvSource(
            delimiterString = " ~ ",
            quoteCharacter = '|',
            value = {
                "1 / (2 - 2) ~ E0233",
                "2147483647 + 1 ~ E0297",
                "-2147483647 - 2 ~ E0297",
                "2147483647 * 2 ~ E0297",
                "(-2147483647 - 1) / -1 ~ E0297",
                "-(-2147483647 - 1) ~ E0297",
                "i32.max + 1 == i32.min ~ E0297",
                "true && 1 / 0 == 0 ~ E0233",
                "false || 1 % 0 == 0 ~ E0233",
                "false && missing ~ E0201",
                "false && seven() == 7 ~ E0226",
                "true || { 1 } == 1 ~ E0226",
                "seven() ~ E0226"
            })
    void anExpressionThatCannotBeFoldedIsReported(String expression, String code) {
        check("fn seven() -> i32 { return 7; }\nconst c = " + expression + ";");

        assertThat(diagnostics).extracting(Diagnostic::code).containsExactly(code);
    }

    @Test
    void eachConstantIsFoldedOnce() {
        var source = new StringBuilder("const a0 = 0;\n");
        for (var index = 1; index < 5_000; index++) {
            source.append(index == 4_999 ? "export const a" : "const a")
                    .append(index)
                    .append(" = a")
                    .append(index - 1)
                    .append(" + a")
                    .append(index - 1)
                    .append(";\n");
        }

        check(source.toString());

        assertThat(diagnostics).isEmpty();
        // One node for `a0`, then three per constant: the addition and the two uses, each the literal of its value.
        assertThat(operations).isEqualTo(1 + 3 * 4_999);
    }

    @Test
    void aConstructionOfConstantsFoldsIntoOneValuePerScalarInLayoutOrder() {
        var value = foldStruct("""
                struct Point { x: i32, y: f32 }
                struct Spawn { at: Point, label: string?, target: string? = null }
                const c = Spawn { label: null, at: Point { y: 0.5, x: 1 } };
                """);

        assertThat(diagnostics).isEmpty();
        assertThat(value.type().displayName()).isEqualTo("Spawn");
        assertThat(value.scalars()).containsExactly(1, 0.5f, null, null);
    }

    @Test
    void aFieldOfAConstantStructIsAConstant() {
        var value = foldStruct("""
                struct Point { x: i32, y: i32 }
                struct Line { head: Point, tail: Point }
                const line = Line { head: Point { x: 1, y: 2 }, tail: Point { x: 3, y: 4 } };
                const c = Line { head: line.tail, tail: Point { x: line.head.y * 10, y: 0 } };
                """);

        assertThat(diagnostics).isEmpty();
        assertThat(value.scalars()).containsExactly(3, 4, 20, 0);
    }

    @Test
    void defaultsAreFoldedThroughTheConstantsTheyUse() {
        var value = foldStruct("""
                struct Point { x: i32, y: i32 = offset + 1 }
                struct Body { position: Point = home, mass: i32 = offset * 10 }
                const c = Body {};
                const offset = 2;
                const home = Point { x: offset };
                """);

        assertThat(diagnostics).isEmpty();
        assertThat(value.scalars()).containsExactly(2, 3, 20);
    }

    @Test
    void everyScalarAStructValueBuildsOrReadsIsChargedToTheBudget() {
        check("""
                export struct Triple { a: i32, b: i32, c: i32 }
                struct Pair { first: Triple, second: i32 }
                const pair = Pair { first: Triple { a: 1, b: 2, c: 3 }, second: 4 };
                export const first = pair.first;
                """);

        assertThat(diagnostics).isEmpty();
        // Three scalars for the triple, four for the pair, then three for the field read.
        assertThat(remainingBudget).isEqualTo(FoldingBudget.LIMIT - 3 - 4 - 3);
    }

    @Test
    void intermediateStringsAndComparisonsAreChargedToTheBudget() {
        var folder = new ConstantFolder();
        var piece = "x".repeat(30_000);
        var joined = binary(BoundBinaryOperator.STRING_CONCATENATE, string(piece), string(piece), BuiltinType.STRING);
        var compared = binary(BoundBinaryOperator.STRING_EQUAL, joined, string("y"), BuiltinType.BOOL);

        var result = folder.fold(compared);

        assertThat(result).isEqualTo(new ConstantFolder.Value(false));
        // 60000 bytes for the concatenation, then 60000 + 1 for the comparison.
        var charged = 120_001L;
        assertThat(folder.budget().charge(FoldingBudget.LIMIT - charged)).isTrue();
        assertThat(folder.budget().charge(1)).isFalse();
    }

    @Test
    void theTextFormOfAConversionIsChargedToTheBudget() {
        var folder = new ConstantFolder();
        var conversion = new BoundExpression.Conversion(
                BuiltinType.STRING, new BoundExpression.IntegerLiteral(-123, SPAN), SPAN);

        assertThat(folder.fold(conversion)).isEqualTo(new ConstantFolder.Value("-123"));
        assertThat(folder.budget().charge(FoldingBudget.LIMIT - 4)).isTrue();
        assertThat(folder.budget().charge(1)).isFalse();
    }

    @Test
    void aComparisonBeyondTheBudgetFailsAndExhaustsIt() {
        var folder = new ConstantFolder();
        var half = string("x".repeat(600_000));
        var tooMuch = binary(BoundBinaryOperator.STRING_EQUAL, half, half, BuiltinType.BOOL);

        assertThat(folder.fold(tooMuch))
                .isInstanceOfSatisfying(
                        ConstantFolder.Failure.class,
                        failure -> assertThat(failure.reason()).isEqualTo(ConstantFolder.Reason.BUDGET_EXHAUSTED));
        var cheap = binary(BoundBinaryOperator.STRING_EQUAL, string("a"), string("a"), BuiltinType.BOOL);
        assertThat(folder.fold(cheap)).isInstanceOf(ConstantFolder.Failure.class);
        var arithmetic = binary(
                BoundBinaryOperator.I32_ADD,
                new BoundExpression.IntegerLiteral(1, SPAN),
                new BoundExpression.IntegerLiteral(2, SPAN),
                BuiltinType.I32);
        assertThat(folder.fold(arithmetic)).isEqualTo(new ConstantFolder.Value(3));
    }

    @Test
    void aStringTooLongForAConstantIsNotChargedButReported() {
        var folder = new ConstantFolder();
        var piece = string("€".repeat(11_000));
        var joined = binary(BoundBinaryOperator.STRING_CONCATENATE, piece, piece, BuiltinType.STRING);

        assertThat(folder.fold(joined))
                .isEqualTo(new ConstantFolder.Failure(ConstantFolder.Reason.TOO_LONG, SPAN, 66_000));
        assertThat(folder.budget().charge(FoldingBudget.LIMIT)).isTrue();
    }

    private static BoundExpression string(String value) {
        return new BoundExpression.StringLiteral(value, SPAN);
    }

    private static BoundExpression binary(
            BoundBinaryOperator operator, BoundExpression left, BoundExpression right, Type type) {
        return new BoundExpression.Binary(operator, left, right, type, SPAN, SPAN);
    }

    /// Returns the value of `const c = expression;`, read from the literal a use of `c` becomes.
    private Object fold(String expression) {
        var module = check("const c = " + expression + ";\nprint(c);");
        var statement = (BoundStatement.ExpressionStatement) module.statements().getLast();
        var print = (BoundExpression.Print) statement.expression();
        return switch ((BoundExpression.Literal) print.argument()) {
            case BoundExpression.IntegerLiteral literal -> literal.value();
            case BoundExpression.LongLiteral literal -> literal.value();
            case BoundExpression.FloatLiteral literal -> literal.value();
            case BoundExpression.BooleanLiteral literal -> literal.value();
            case BoundExpression.StringLiteral literal -> literal.value();
            case BoundExpression.NullLiteral _ -> throw new IllegalStateException("null is never a constant");
            case BoundExpression.FunctionConstant constant ->
                constant.function() instanceof FunctionSymbol function ? function.name() : constant.function();
        };
    }

    /// Returns the value of the constant `c` that `declarations` declare, read from the value a use of `c` becomes.
    private BoundExpression.CompoundConstant foldStruct(String declarations) {
        var module = check(declarations + "var v = c;\n");
        var declaration =
                (BoundStatement.ModuleVariableDeclaration) module.statements().getLast();
        assertThat(declaration.initializer())
                .as("%s", diagnostics)
                .isInstanceOf(BoundExpression.CompoundConstant.class);
        return (BoundExpression.CompoundConstant) declaration.initializer();
    }

    private BoundModule check(String text) {
        var source = new SourceText("test.script", text);
        var bag = new DiagnosticBag(source);
        var syntax = Parser.parse(source, Lexer.tokenize(source, bag), bag);
        var context = new BindingContext(bag, GlobalScope.EMPTY);
        var module = Checker.check(syntax, "test", context);
        diagnostics = bag.diagnostics();
        operations = context.folder().operations();
        remainingBudget = context.folder().budget().remaining();
        return module;
    }
}
