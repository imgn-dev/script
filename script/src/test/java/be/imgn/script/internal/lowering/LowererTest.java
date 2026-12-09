package be.imgn.script.internal.lowering;

import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.runtime.CompilerRuntime;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundModule;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.BuiltinFunction;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.Checker;
import be.imgn.script.internal.semantics.LocalVariable;
import be.imgn.script.internal.syntax.Lexer;
import be.imgn.script.internal.syntax.Parser;
import be.imgn.script.internal.syntax.SourceSpan;
import be.imgn.script.internal.syntax.SourceText;
import be.imgn.script.internal.vm.GlobalScope;
import java.util.List;
import org.junit.jupiter.api.Test;

class LowererTest {

    @Test
    void aWhileBecomesALoopWithItsCondition() {
        var loop = (BoundStatement.Loop) lower("while 1 > 2 { }").statements().getFirst();

        assertThat(loop.condition()).isInstanceOf(BoundExpression.Binary.class);
        assertThat(loop.step()).isEmpty();
        assertThat(loop.completesNormally()).isTrue();
    }

    @Test
    void aWhileTrueBecomesALoopWithoutCondition() {
        var loop = (BoundStatement.Loop) lower("while true { }").statements().getFirst();

        assertThat(loop.condition()).isNull();
        assertThat(loop.completesNormally()).isFalse();
    }

    @Test
    void aCompoundAssignmentBecomesAnAssignmentOfTheOperation() {
        var block = ((BoundStatement.BlockStatement)
                        lower("{ var n = 1; n *= 3; }").statements().getFirst())
                .block();

        var assignment = (BoundStatement.Assignment) block.statements().get(1);
        var operation = (BoundExpression.Binary) assignment.value();
        assertThat(operation.operator().name()).isEqualTo("I32_MULTIPLY");
        assertThat(operation.left()).isInstanceOf(BoundExpression.LocalRead.class);
    }

    @Test
    void aConversionToTheOperandsOwnTypeDisappears() {
        var block = ((BoundStatement.BlockStatement) lower("{ let n = 1; let m = i32(n); let x = f32(n); }")
                        .statements()
                        .getFirst())
                .block();

        var same = (BoundStatement.VariableDeclaration) block.statements().get(1);
        var other = (BoundStatement.VariableDeclaration) block.statements().get(2);
        assertThat(same.initializer()).isInstanceOf(BoundExpression.LocalRead.class);
        assertThat(other.initializer()).isInstanceOf(BoundExpression.Conversion.class);
    }

    @Test
    void anInterpolationBecomesACallJoiningItsTextsAndTheTextFormsOfItsParts() {
        var call = (BoundExpression.BuiltinCall) printedValue("{ let n = 1; print(\"n = ${n}\"); }");

        assertThat(call.function().compilation())
                .isEqualTo(new BuiltinFunction.Helper(CompilerRuntime.STRINGS_INTERPOLATE_2));
        assertThat(call.arguments().getFirst()).isEqualTo(new BoundExpression.StringLiteral("n = ", call.span()));
        assertThat(call.arguments().get(1)).isInstanceOf(BoundExpression.Conversion.class);
    }

    @Test
    void anInterpolationOfOneStringIsThatString() {
        assertThat(printedValue("{ let s = \"a\"; print(\"${s}\"); }")).isInstanceOf(BoundExpression.LocalRead.class);
    }

    @Test
    void anInterpolationOfFiveTextsOrMoreJoinsThemThroughAnArray() {
        var call = (BoundExpression.BuiltinCall) printedValue("{ let n = 1; print(\"${n}-${n}-${n}\"); }");

        assertThat(call.arguments()).hasSize(5);
        assertThat(call.function().compilation())
                .isEqualTo(new BuiltinFunction.ArrayHelper(CompilerRuntime.STRINGS_INTERPOLATE_ARRAY));
    }

    @Test
    void statementsAfterOneThatCannotCompleteAreDropped() {
        var module = lower("print(1);\nwhile true { }\nprint(2);\nprint(3);");

        assertThat(module.statements()).hasSize(2);
    }

    @Test
    void theValueOfABlockWhoseEndCannotBeReachedIsDropped() {
        var block = ((BoundStatement.BlockStatement)
                        lower("{ let v = { while true { } 1 }; }").statements().getFirst())
                .block();

        var initializer = (BoundStatement.BlockStatement) block.statements().getFirst();
        assertThat(initializer.block().value()).isNull();
    }

    @Test
    void aDeclarationWhoseValueCannotCompleteStoresNothingAndEndsItsBlock() {
        var block = ((BoundStatement.BlockStatement) lower("{ let v = { while true { } 1 }; print(v); }")
                        .statements()
                        .getFirst())
                .block();

        assertThat(block.statements()).singleElement().isInstanceOf(BoundStatement.BlockStatement.class);
        assertThat(block.completesNormally()).isFalse();
    }

    @Test
    void anOperationWhoseOperandCannotCompleteBecomesItsOperandsUpToThatOne() {
        var block = ((BoundStatement.BlockStatement) lower("{ print(1 + { while true { } 2 }); }")
                        .statements()
                        .getFirst())
                .block();

        var print = (BoundStatement.BlockStatement) block.statements().getFirst();
        var addition =
                (BoundStatement.BlockStatement) print.block().statements().getFirst();
        assertThat(addition.block().statements()).hasSize(2);
        var left = (BoundStatement.ExpressionStatement)
                addition.block().statements().getFirst();
        assertThat(left.expression()).isInstanceOf(BoundExpression.IntegerLiteral.class);
        assertThat(addition.block().statements().getLast()).isInstanceOf(BoundStatement.BlockStatement.class);
        assertThat(addition.completesNormally()).isFalse();
    }

    @Test
    void anAndWhoseRightOperandCannotCompleteBecomesTheIfItStandsFor() {
        var ifValue = (BoundExpression.IfValue) printedValue("{ let c = 1 > 2; print(c && { while true { } true }); }");

        assertThat(ifValue.arms().getFirst().block().completesNormally()).isFalse();
        assertThat(ifValue.elseBlock().value()).isEqualTo(new BoundExpression.BooleanLiteral(false, ifValue.span()));
    }

    @Test
    void anIfWhoseFirstConditionCannotCompleteBecomesThatCondition() {
        var statement =
                lower("if ({ while true { } true }) { print(1); }").statements().getFirst();

        assertThat(statement).isInstanceOf(BoundStatement.BlockStatement.class);
        assertThat(statement.completesNormally()).isFalse();
    }

    @Test
    void theArmsAfterAConditionThatCannotCompleteGiveWayToThatCondition() {
        var block = ((BoundStatement.BlockStatement)
                        lower("{ let c = 1 > 2; if c { print(1); } else if ({ while true { } true }) { print(2); } "
                                        + "else { print(3); } }")
                                .statements()
                                .getFirst())
                .block();

        var ifStatement = (BoundStatement.If) block.statements().getLast();
        assertThat(ifStatement.arms()).hasSize(1);
        var elseBlock = requireNonNull(ifStatement.elseBlock());
        assertThat(elseBlock.statements()).singleElement().isInstanceOf(BoundStatement.BlockStatement.class);
        assertThat(elseBlock.completesNormally()).isFalse();
    }

    @Test
    void anExclusiveForBecomesABlockWithALoopWhileTheVariableIsBelowTheEnd() {
        var block = ((BoundStatement.BlockStatement)
                        lower("for i in 0..3 { print(i); }").statements().getFirst())
                .block();

        assertThat(block.statements()).hasSize(3);
        var end = ((BoundStatement.VariableDeclaration) block.statements().get(1)).variable();
        assertThat(end.kind()).isEqualTo(LocalVariable.LocalKind.HIDDEN);
        var loop = (BoundStatement.Loop) block.statements().get(2);
        var condition = (BoundExpression.Binary) requireNonNull(loop.condition());
        assertThat(condition.operator().name()).isEqualTo("I32_LESS");
        assertThat(loop.step()).singleElement().isInstanceOf(BoundStatement.Assignment.class);
        assertThat(loop.completesNormally()).isTrue();
    }

    @Test
    void anInclusiveForTestsTheRangeOnceAndLeavesAtTheEndBeforeIncrementing() {
        var block = ((BoundStatement.BlockStatement)
                        lower("for i in 0..=3 { print(i); }").statements().getFirst())
                .block();

        var guard = (BoundStatement.If) block.statements().get(2);
        var condition =
                (BoundExpression.Binary) guard.arms().getFirst().condition().head();
        assertThat(condition.operator().name()).isEqualTo("I32_LESS_OR_EQUAL");
        var loop = (BoundStatement.Loop)
                guard.arms().getFirst().block().statements().getFirst();
        assertThat(loop.condition()).isNull();
        assertThat(loop.step()).hasSize(2);
        var leave = (BoundStatement.If) loop.step().getFirst();
        assertThat(leave.arms().getFirst().block().statements())
                .singleElement()
                .isInstanceOf(BoundStatement.Break.class);
        assertThat(loop.completesNormally()).isTrue();
    }

    /// A sequence is marked as never completing, so it must contain an operand that cannot complete.
    @Test
    void aSequenceOfOperandsThatAllCompleteIsRejected() {
        var span = SourceSpan.emptyAt(0);
        var operands = List.<BoundExpression>of(new BoundExpression.IntegerLiteral(1, span));

        assertThatThrownBy(() -> Completion.sequence(operands, BuiltinType.I32, span))
                .isInstanceOf(IllegalStateException.class);
    }

    /// Returns the lowered argument of the `print` that ends the block of `text`.
    private static BoundExpression printedValue(String text) {
        var block = ((BoundStatement.BlockStatement) lower(text).statements().getFirst()).block();
        var print = (BoundStatement.ExpressionStatement) block.statements().getLast();
        return ((BoundExpression.Print) print.expression()).argument();
    }

    private static BoundModule lower(String text) {
        var source = new SourceText("test.script", text);
        var bag = new DiagnosticBag(source);
        var module =
                Checker.check(Parser.parse(source, Lexer.tokenize(source, bag), bag), "test", GlobalScope.EMPTY, bag);
        // Unreachable code is a warning, which some cases have on purpose.
        assertThat(bag.hasErrors()).isFalse();
        return Lowerer.lower(module);
    }
}
