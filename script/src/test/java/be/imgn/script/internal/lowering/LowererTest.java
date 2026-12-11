package be.imgn.script.internal.lowering;

import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import be.imgn.script.internal.compiler.CompilerSettings;
import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.layout.ScalarKind;
import be.imgn.script.internal.runtime.CompilerRuntime;
import be.imgn.script.internal.semantics.BoundBinaryOperator;
import be.imgn.script.internal.semantics.BoundCondition;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundModule;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.BoundUnaryOperator;
import be.imgn.script.internal.semantics.BuiltinFunction;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.Checker;
import be.imgn.script.internal.semantics.LocalVariable;
import be.imgn.script.internal.semantics.MemberFixtures;
import be.imgn.script.internal.semantics.ScalarPlace;
import be.imgn.script.internal.syntax.Lexer;
import be.imgn.script.internal.syntax.Parser;
import be.imgn.script.internal.syntax.SourceSpan;
import be.imgn.script.internal.syntax.SourceText;
import be.imgn.script.internal.vm.GlobalScope;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class LowererTest {

    private static final String POINT = "struct Point { x: i32, y: i32 }\n";
    private static final String LINE = "struct Vec { x: i32, y: i32 }\nstruct Line { head: Vec, tail: Vec }\n";
    private static final String OUTCOME =
            "enum Outcome { Hit { damage: i32, critical: bool }, Heal(i32), Miss, Taunt(string, f32) }\n";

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
        var statements = ((BoundStatement.BlockStatement)
                        lower("{ let c = 1 > 2; print(c && { while true { } true }); }")
                                .statements()
                                .getFirst())
                .block()
                .statements();

        // The 'if' holds a loop, which the spilling keeps off the operand stack of 'print': a hidden local holds it.
        var spilled = (BoundStatement.VariableDeclaration) statements.get(statements.size() - 2);
        var print = (BoundStatement.ExpressionStatement) statements.getLast();
        assertThat(((BoundExpression.Print) print.expression()).argument())
                .isInstanceOfSatisfying(
                        BoundExpression.LocalRead.class,
                        read -> assertThat(read.variable()).isSameAs(spilled.variable()));
        var ifValue = (BoundExpression.IfValue) spilled.initializer();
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

    @Test
    void aStructLocalBecomesOneLocalPerScalarNamedAfterItsPath() {
        var statements = functionBody(POINT + "fn f() { let p = Point { x: 1, y: 2 }; print(p.y); }");

        assertThat(statements).hasSize(3);
        var x = ((BoundStatement.VariableDeclaration) statements.get(0)).variable();
        var y = ((BoundStatement.VariableDeclaration) statements.get(1)).variable();
        assertThat(x.name()).isEqualTo("p$x");
        assertThat(y.name()).isEqualTo("p$y");
        assertThat(y.kind()).isEqualTo(LocalVariable.LocalKind.LET);
        var print = (BoundExpression.Print) ((BoundStatement.ExpressionStatement) statements.get(2)).expression();
        assertThat(((BoundExpression.LocalRead) print.argument()).variable()).isSameAs(y);
    }

    @Test
    void aStructParameterBecomesOneParameterPerScalar() {
        var function =
                lower(POINT + "fn f(a: Point, scale: i32) { }").functions().getFirst();

        assertThat(function.parameters()).extracting(LocalVariable::name).containsExactly("a$x", "a$y", "scale");
        assertThat(function.parameters().getFirst().kind()).isEqualTo(LocalVariable.LocalKind.PARAMETER);
    }

    @Test
    void aConstructionInLayoutOrderNeedsNoHiddenLocals() {
        var statements =
                functionBody(POINT + "fn g() -> i32 { return 1; } fn f() { let p = Point { x: g(), y: g() }; }");

        assertThat(statements).hasSize(2);
        assertThat(((BoundStatement.VariableDeclaration) statements.get(0)).initializer())
                .isInstanceOf(BoundExpression.Call.class);
    }

    @Test
    void aConstructionOutOfLayoutOrderWhoseOtherInitialisersArePureNeedsNoHiddenLocals() {
        var statements = functionBody(POINT + "fn g() -> i32 { return 1; } fn f() { let p = Point { y: g(), x: 2 }; }");

        assertThat(statements).hasSize(2);
        assertThat(((BoundStatement.VariableDeclaration) statements.get(0)).initializer())
                .isInstanceOf(BoundExpression.IntegerLiteral.class);
        assertThat(((BoundStatement.VariableDeclaration) statements.get(1)).initializer())
                .isInstanceOf(BoundExpression.Call.class);
    }

    @Test
    void aConstructionOutOfLayoutOrderStoresItsImpureInitialisersInWrittenOrder() {
        var statements = functionBody(
                POINT + "fn g(n: i32) -> i32 { return n; } fn f() { let p = Point { y: g(1), x: g(2) }; }");

        assertThat(statements).hasSize(4);
        var first = (BoundStatement.VariableDeclaration) statements.get(0);
        var second = (BoundStatement.VariableDeclaration) statements.get(1);
        assertThat(first.variable().kind()).isEqualTo(LocalVariable.LocalKind.HIDDEN);
        var firstArgument =
                ((BoundExpression.Call) first.initializer()).arguments().getFirst();
        assertThat(((BoundExpression.IntegerLiteral) firstArgument).value()).isEqualTo(1);
        var x = (BoundStatement.VariableDeclaration) statements.get(2);
        var y = (BoundStatement.VariableDeclaration) statements.get(3);
        assertThat(x.variable().name()).isEqualTo("p$x");
        assertThat(((BoundExpression.LocalRead) x.initializer()).variable()).isSameAs(second.variable());
        assertThat(((BoundExpression.LocalRead) y.initializer()).variable()).isSameAs(first.variable());
    }

    @Test
    void aFieldOfATemporaryIsItsSliceAfterTheEffectsOfTheOtherFields() {
        var statements = functionBody(LINE
                + "fn g() -> i32 { return 1; } fn f() { print(Line { head: Vec { x: g(), y: 1 }, tail: Vec { x: 2,"
                + " y: g() } }.head.x); }");

        var print = (BoundExpression.Print) ((BoundStatement.ExpressionStatement) statements.getFirst()).expression();
        var block = ((BoundExpression.BlockValue) print.argument()).block();
        assertThat(block.statements()).hasSize(2);
        var first = (BoundStatement.VariableDeclaration) block.statements().getFirst();
        assertThat(first.variable().kind()).isEqualTo(LocalVariable.LocalKind.HIDDEN);
        assertThat(((BoundExpression.LocalRead) requireNonNull(block.value())).variable())
                .isSameAs(first.variable());
    }

    @Test
    void aFieldOfATemporaryWhoseOtherFieldsHaveNoEffectIsItsValue() {
        var statements = functionBody(LINE
                + "fn g() -> i32 { return 1; } fn f() { print(Line { head: Vec { x: 1, y: 2 }, tail: Vec { x: 3,"
                + " y: g() } }.tail.y); }");

        var print = (BoundExpression.Print) ((BoundStatement.ExpressionStatement) statements.getFirst()).expression();
        assertThat(print.argument()).isInstanceOf(BoundExpression.Call.class);
    }

    @Test
    void equalityComparesEveryScalarCombinedWithAnEagerAnd() {
        var statements = functionBody(POINT + "fn f(a: Point, b: Point) -> bool { return a == b; }");

        var returned = requireNonNull(((BoundStatement.Return) statements.getFirst()).value());
        var and = (BoundExpression.Binary) returned;
        assertThat(and.operator()).isEqualTo(BoundBinaryOperator.BOOL_EAGER_AND);
        var x = (BoundExpression.Binary) and.left();
        assertThat(x.operator()).isEqualTo(BoundBinaryOperator.I32_EQUAL);
        assertThat(((BoundExpression.LocalRead) x.left()).variable().name()).isEqualTo("a$x");
        assertThat(((BoundExpression.LocalRead) x.right()).variable().name()).isEqualTo("b$x");
    }

    @Test
    void inequalityIsTheNegatedEquality() {
        var statements = functionBody(POINT + "fn f(a: Point, b: Point) -> bool { return a != b; }");

        var returned = (BoundExpression.Unary) requireNonNull(((BoundStatement.Return) statements.getFirst()).value());
        assertThat(returned.operator()).isEqualTo(BoundUnaryOperator.BOOL_NOT);
        assertThat(returned.operand()).isInstanceOf(BoundExpression.Binary.class);
    }

    @Test
    void aWholeValueAssignmentReadsEverySourceBeforeStoringAny() {
        var statements = functionBody(POINT + "fn f() { var p = Point { x: 1, y: 2 }; p = Point { x: p.y, y: p.x }; }");

        var assignment = (BoundStatement.ScalarAssignment) statements.getLast();
        assertThat(assignment.targets())
                .extracting(
                        target -> ((ScalarPlace.LocalPlace) target).variable().name())
                .containsExactly("p$x", "p$y");
        assertThat(assignment.sources())
                .extracting(source ->
                        ((BoundExpression.LocalRead) source).variable().name())
                .containsExactly("p$y", "p$x");
    }

    @Test
    void aCompoundReturnWritesTheRegistersOfTheScalarsAfterTheFirstThenReturnsTheFirst() {
        var statements = functionBody("struct Mixed { a: i32, b: f32, c: i32, d: string }\n"
                + "fn f(x: f32) -> Mixed { return Mixed { a: 1, b: x, c: 2, d: \"s\" }; }");

        assertThat(statements)
                .extracting(statement -> statement.getClass().getSimpleName())
                .containsExactly("RegisterWrite", "RegisterWrite", "RegisterWrite", "Return");
        var writes = statements.subList(0, 3).stream()
                .map(BoundStatement.RegisterWrite.class::cast)
                .toList();
        assertThat(writes)
                .extracting(BoundStatement.RegisterWrite::kind, BoundStatement.RegisterWrite::index)
                .containsExactly(tuple(ScalarKind.FLOAT, 0), tuple(ScalarKind.INT, 0), tuple(ScalarKind.REFERENCE, 0));
        assertThat(((BoundStatement.Return) statements.getLast()).value())
                .isInstanceOf(BoundExpression.IntegerLiteral.class);
    }

    @Test
    void aCompoundReturnFirstStoresTheScalarsThatAreNeitherLiteralsNorLocalReads() {
        var statements =
                functionBody(POINT + "fn g() -> i32 { return 1; } fn f() -> Point { return Point { x: g(), y: 2 }; }");

        var stored = (BoundStatement.VariableDeclaration) statements.getFirst();
        assertThat(stored.variable().kind()).isEqualTo(LocalVariable.LocalKind.HIDDEN);
        assertThat(stored.initializer()).isInstanceOf(BoundExpression.Call.class);
        assertThat(statements.get(1)).isInstanceOf(BoundStatement.RegisterWrite.class);
        var returned =
                (BoundExpression.LocalRead) requireNonNull(((BoundStatement.Return) statements.getLast()).value());
        assertThat(returned.variable()).isSameAs(stored.variable());
    }

    @Test
    void aCallOfAFunctionReturningAStructReadsEveryRegisterEvenWhenDiscarded() {
        var statements = functionBody(POINT + "fn make() -> Point { return Point { x: 1, y: 2 }; } fn f() { make(); }");

        assertThat(statements).hasSize(2);
        var result = (BoundStatement.VariableDeclaration) statements.getFirst();
        assertThat(result.initializer()).isInstanceOf(BoundExpression.Call.class);
        var register = (BoundStatement.VariableDeclaration) statements.getLast();
        assertThat(register.initializer())
                .isEqualTo(new BoundExpression.RegisterRead(
                        ScalarKind.INT,
                        0,
                        BuiltinType.I32,
                        register.initializer().span()));
    }

    @Test
    void aCompoundIfAssignsItsResultLocalsAtTheEndOfEachBranchThatCompletes() {
        var statements = functionBody(POINT
                + "fn f(c: bool, q: Point) -> Point { let p = if c { Point { x: 1, y: 2 } } else { return q; q };"
                + " return p; }");

        var scope = statementScope(statements, "p$x", "p$y");
        var results = scope.subList(0, 2).stream()
                .map(BoundStatement.VariableDeclaration.class::cast)
                .toList();
        assertThat(results).allSatisfy(result -> {
            assertThat(result.variable().kind()).isEqualTo(LocalVariable.LocalKind.HIDDEN);
            assertThat(result.initializer()).isInstanceOf(BoundExpression.IntegerLiteral.class);
        });
        var ifStatement = (BoundStatement.If) scope.get(2);
        var assignment = (BoundStatement.ScalarAssignment)
                ifStatement.arms().getFirst().block().statements().getLast();
        assertThat(assignment.targets())
                .extracting(target -> ((ScalarPlace.LocalPlace) target).variable())
                .containsExactly(results.get(0).variable(), results.get(1).variable());
        var elseBlock = requireNonNull(ifStatement.elseBlock());
        assertThat(elseBlock.completesNormally()).isFalse();
        assertThat(elseBlock.statements()).noneMatch(BoundStatement.ScalarAssignment.class::isInstance);
    }

    @Test
    void aCompoundIfNoBranchOfWhichCompletesBecomesItsStatementForm() {
        var statements = functionBody(POINT
                + "fn f(c: bool, q: Point) -> Point { let p = if c { return q; q } else { return q; q }; return p; }");

        assertThat(statements).hasSize(1);
        var ifStatement = (BoundStatement.If) statements.getFirst();
        assertThat(ifStatement.completesNormally()).isFalse();
    }

    @Test
    void aCompoundModuleVariableIsACellPerScalarInitialisedByAFunctionOfItsOwn() {
        var module = lower(POINT + "var p = Point { x: 1, y: 2 };\nfn f() -> i32 { return p.y; }");

        var initializer = module.functions().getLast();
        assertThat(initializer.symbol().name()).isEqualTo("$init$p");
        var declaration = ((BoundStatement.BlockStatement) module.statements().getFirst()).block();
        var assignment =
                (BoundStatement.ScalarAssignment) declaration.statements().getLast();
        assertThat(assignment.targets())
                .extracting(
                        target -> ((ScalarPlace.CellPlace) target).variable().name())
                .containsExactly("p$x", "p$y");
        var read = requireNonNull(((BoundStatement.Return)
                        module.functions().getFirst().body().statements().getFirst())
                .value());
        assertThat(((BoundExpression.ModuleVariableRead) read).variable().name())
                .isEqualTo("p$y");
    }

    /// A sequence is marked as never completing, so it must contain an operand that cannot complete.
    @Test
    void aVariantWritesItsTagItsFieldsAndTheNeutralValueOfEverySlotItDoesNotUse() {
        var statements = functionBody(OUTCOME + "fn f(n: i32) { let o = Outcome.Heal(n); }");

        assertThat(statements)
                .extracting(statement -> ((BoundStatement.VariableDeclaration) statement)
                        .variable()
                        .name())
                .containsExactly("o$tag", "o$int0", "o$int1", "o$float0", "o$ref0");
        assertThat(statements)
                .extracting(statement -> ((BoundStatement.VariableDeclaration) statement).initializer())
                .satisfiesExactly(
                        tag -> assertThat(((BoundExpression.IntegerLiteral) tag).value())
                                .isEqualTo(1),
                        amount -> assertThat(((BoundExpression.LocalRead) amount)
                                        .variable()
                                        .name())
                                .isEqualTo("n"),
                        int1 -> assertThat(((BoundExpression.IntegerLiteral) int1).value())
                                .isZero(),
                        float0 -> assertThat(((BoundExpression.FloatLiteral) float0).value())
                                .isZero(),
                        ref0 -> assertThat(ref0).isInstanceOf(BoundExpression.NullLiteral.class));
    }

    @Test
    void sumTypeEqualityComparesTheTagsThenTheSlotsOfTheLeftVariantChosenByASwitch() {
        var statements = functionBody(OUTCOME + "fn f(a: Outcome, b: Outcome) -> bool { return a == b; }");

        var and = (BoundExpression.Binary) requireNonNull(((BoundStatement.Return) statements.getFirst()).value());
        assertThat(and.operator()).isEqualTo(BoundBinaryOperator.BOOL_EAGER_AND);
        var tags = (BoundExpression.Binary) and.left();
        assertThat(((BoundExpression.LocalRead) tags.left()).variable().name()).isEqualTo("a$tag");
        assertThat(((BoundExpression.LocalRead) tags.right()).variable().name()).isEqualTo("b$tag");
        var switchValue = (BoundExpression.SwitchValue) and.right();
        assertThat(((BoundExpression.LocalRead) switchValue.selector())
                        .variable()
                        .name())
                .isEqualTo("a$tag");
        assertThat(switchValue.cases()).hasSize(4);
        var hit = (BoundExpression.Binary) switchValue.cases().get(0);
        assertThat(hit.operator()).isEqualTo(BoundBinaryOperator.BOOL_EAGER_AND);
        var heal = (BoundExpression.Binary) switchValue.cases().get(1);
        assertThat(((BoundExpression.LocalRead) heal.left()).variable().name()).isEqualTo("a$int0");
        assertThat(((BoundExpression.BooleanLiteral) switchValue.cases().get(2)).value())
                .isTrue();
        var taunt = (BoundExpression.Binary) switchValue.cases().get(3);
        assertThat(((BoundExpression.Binary) taunt.left()).operator())
                .isEqualTo(BoundBinaryOperator.NULLABLE_STRING_EQUAL);
    }

    @Test
    void equalityOfASumTypeWithoutFieldsComparesOnlyTheTags() {
        var statements = functionBody(
                "enum Direction { North, South }\nfn f(a: Direction, b: Direction) -> bool { return a == b; }");

        var tags = (BoundExpression.Binary) requireNonNull(((BoundStatement.Return) statements.getFirst()).value());
        assertThat(tags.operator()).isEqualTo(BoundBinaryOperator.I32_EQUAL);
        assertThat(((BoundExpression.LocalRead) tags.left()).variable().name()).isEqualTo("a$tag");
    }

    @Test
    void aCompoundMatchValueAssignsItsResultLocalsInEveryArmThatCompletes() {
        var statements = functionBody(POINT
                + "fn f(n: i32, q: Point) -> Point { let p = match n { 0 => Point { x: 1, y: 2 }, _ => { return q; } };"
                + " return p; }");

        var results = statementScope(statements, "p$x", "p$y").subList(0, 2).stream()
                .map(BoundStatement.VariableDeclaration.class::cast)
                .map(BoundStatement.VariableDeclaration::variable)
                .toList();
        assertThat(results).allSatisfy(result -> assertThat(result.kind()).isEqualTo(LocalVariable.LocalKind.HIDDEN));
        var match = loweredMatchIn(statements);
        var assignment = (BoundStatement.ScalarAssignment)
                requireNonNull(match.arms().getFirst().body()).statements().getLast();
        assertThat(assignment.targets())
                .extracting(target -> ((ScalarPlace.LocalPlace) target).variable())
                .containsExactlyElementsOf(results);
        var neverArm = requireNonNull(match.arms().getLast().body());
        assertThat(neverArm.completesNormally()).isFalse();
        assertThat(neverArm.statements()).noneMatch(BoundStatement.ScalarAssignment.class::isInstance);
    }

    @Test
    void anIfLetValueOfAScalarTypeAssignsOneResultLocalInBothBranches() {
        var statements =
                functionBody("fn f(o: Option<i32>) -> i32 { let v = if let Some(x) = o { x } else { 0 }; return v; }");

        var initializer = ((BoundStatement.VariableDeclaration) statements.getFirst()).initializer();
        var value = ((BoundExpression.BlockValue) initializer).block();
        var result = ((BoundStatement.VariableDeclaration) value.statements().getFirst()).variable();
        assertThat(result.kind()).isEqualTo(LocalVariable.LocalKind.HIDDEN);
        assertThat(result.type()).isEqualTo(BuiltinType.I32);
        assertThat(value.value()).isEqualTo(new BoundExpression.LocalRead(result, result.declarationSpan()));
        var match = loweredMatchIn(value.statements());
        var thenAssignment = (BoundStatement.Assignment)
                requireNonNull(match.arms().getFirst().body()).statements().getLast();
        var elseAssignment = (BoundStatement.Assignment)
                requireNonNull(match.otherwise()).statements().getLast();
        assertThat(thenAssignment.variable()).isSameAs(result);
        assertThat(elseAssignment.variable()).isSameAs(result);
    }

    @Test
    void anIfLetInTheMiddleOfAnElseIfChainTakesTheRestOfTheChainAsItsOtherwise() {
        var statements = functionBody("fn f(c: bool, d: bool, o: Option<i32>) -> i32 {"
                + " if c { return 0; } else if let Some(n) = o { return n; }"
                + " else if d { return 2; } else { return 3; } }");

        var ifStatement = (BoundStatement.If) statements.getFirst();
        assertThat(ifStatement.arms()).hasSize(1);
        var match = loweredMatchIn(requireNonNull(ifStatement.elseBlock()).statements());
        var rest = (BoundStatement.If)
                requireNonNull(match.otherwise()).statements().getFirst();
        assertThat(rest.arms()).hasSize(1);
        assertThat(rest.elseBlock()).isNotNull();
        assertThat(match.completesNormally()).isFalse();
    }

    @Test
    void aMatchNoArmOfWhichCompletesIsItsStatementFormWithoutResultLocals() {
        var statements = functionBody(POINT
                + "fn f(n: i32, q: Point) -> Point { let p = match n { 0 => { return q; } _ => { return q; } };"
                + " return p; }");

        assertThat(statements).hasSize(1);
        assertThat(statements.getFirst().completesNormally()).isFalse();
        assertThat(loweredMatchIn(statements).completesNormally()).isFalse();
    }

    @Test
    void aScrutineeThatIsNotALocalIsStoredOnceInAHiddenLocal() {
        var statements =
                functionBody("fn g() -> i32 { return 1; } fn f() { match g() { 0 => print(0), n if n > 1 => print(n),"
                        + " _ => print(1) } }");

        var block = ((BoundStatement.BlockStatement) statements.getFirst()).block();
        var stored = (BoundStatement.VariableDeclaration) block.statements().getFirst();
        assertThat(stored.variable().kind()).isEqualTo(LocalVariable.LocalKind.HIDDEN);
        assertThat(loweredMatchIn(statements).scrutinee()).containsExactly(stored.variable());
    }

    @Test
    void theArmsAfterAGuardThatCannotCompleteAreLeftOut() {
        var statements =
                functionBody("fn f(x: i32) -> i32 { return match x { _ if { return 1; true } => 2, _ => 3 }; }");

        var match = loweredMatchIn(statements);
        assertThat(match.arms().getFirst().guard()).isNotNull();
        assertThat(match.arms().getFirst().body()).isNull();
        assertThat(match.arms().getLast().body()).isNull();
        assertThat(match.otherwise()).isNull();
        assertThat(match.completesNormally()).isFalse();
    }

    /// A mapped call used as a scrutinee is materialised into hidden locals, one per scalar of its `Result`'s
    /// layout (milestone 4 design 7.8), which the lowered match reads directly; the spilling leaves the
    /// materialised call a statement of the function's body, where the stack is empty.
    @Test
    void aMatchOverAMappedCallMaterialisesItsResultIntoHiddenLocals() {
        var statements = lower(
                        "fn f(lookup: Lookup) -> i32 { return match lookup.parse(\"1\") { Ok(n) => n, Err(_) => 0 }; }",
                        MemberFixtures.mappingScope())
                .functions()
                .getLast()
                .body()
                .statements();

        var materialised = statements.stream()
                .filter(BoundStatement.MaterialisedCall.class::isInstance)
                .map(BoundStatement.MaterialisedCall.class::cast)
                .findFirst()
                .orElseThrow();
        assertThat(materialised.targets())
                .extracting(LocalVariable::name, LocalVariable::kind)
                .containsExactly(
                        tuple("result$tag", LocalVariable.LocalKind.HIDDEN),
                        tuple("result$int0", LocalVariable.LocalKind.HIDDEN),
                        tuple("result$ref0", LocalVariable.LocalKind.HIDDEN));
        assertThat(materialised.mapping().name()).isEqualTo("Lookup$parse");
        assertThat(loweredMatchIn(statements).scrutinee()).containsExactlyElementsOf(materialised.targets());
    }

    /// The error of a materialised call is stored only when a pattern tests or binds it.
    @ParameterizedTest
    @CsvSource(
            delimiter = ';',
            value = {
                "Ok(n) => n, Err(_) => 0; false",
                "Ok(n) => n, Err(message) => message.length; true",
                "Ok(n) => n, Err(\"x\") => 1, Err(_) => 0; true",
                "Ok(_) | Err(_) => 0; false"
            })
    void aMaterialisedCallStoresItsErrorOnlyWhenAPatternReadsIt(String arms, boolean errorRead) {
        var statements = lower(
                        "fn f(lookup: Lookup) -> i32 { return match lookup.parse(\"1\") { " + arms + " }; }",
                        MemberFixtures.mappingScope())
                .functions()
                .getLast()
                .body()
                .statements();

        assertThat(statements)
                .filteredOn(BoundStatement.MaterialisedCall.class::isInstance)
                .singleElement()
                .extracting(statement -> ((BoundStatement.MaterialisedCall) statement).errorRead())
                .isEqualTo(errorRead);
    }

    /// A mapped call's `Result` stored in a local is materialised with its error, which a later read may need; one
    /// discarded with `let _` without it, leaving only the materialisation (milestone 4 design 3.3).
    @ParameterizedTest
    @CsvSource(
            delimiterString = " ~ ",
            value = {"let r = lookup.parse(\"1\"); print(r == Ok(1)); ~ true", "let _ = lookup.parse(\"1\"); ~ false"})
    void aStoredResultKeepsItsErrorAndADiscardedOneDropsIt(String statements, boolean errorRead) {
        var lowered = lower("fn f(lookup: Lookup) { " + statements + " }", MemberFixtures.mappingScope())
                .functions()
                .getLast()
                .body()
                .statements();

        assertThat(lowered)
                .filteredOn(BoundStatement.MaterialisedCall.class::isInstance)
                .singleElement()
                .extracting(statement -> ((BoundStatement.MaterialisedCall) statement).errorRead())
                .isEqualTo(errorRead);
        if (!errorRead) {
            assertThat(lowered).singleElement().isInstanceOf(BoundStatement.MaterialisedCall.class);
        }
    }

    /// Only a Java call or construction with an exception mapping can be materialised.
    @Test
    void aMaterialisedCallIsAMappedJavaCall() {
        var span = SourceSpan.emptyAt(0);
        var literal = new BoundExpression.IntegerLiteral(1, span);

        assertThatThrownBy(() -> new BoundStatement.MaterialisedCall(literal, List.of(), true, span))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("not a mapped Java call: ");
    }

    @Test
    void vectorAdditionAddsTheComponentsPairwiseInLayoutOrder() {
        var statements = functionBody("fn f(a: vec3, b: vec3) { let c = a + b; }");

        assertThat(statements).hasSize(3);
        for (var index = 0; index < statements.size(); index++) {
            var component = "xyz".substring(index, index + 1);
            var declaration = (BoundStatement.VariableDeclaration) statements.get(index);
            assertThat(declaration.variable().name()).isEqualTo("c$" + component);
            var sum = (BoundExpression.Binary) declaration.initializer();
            assertThat(sum.operator()).isEqualTo(BoundBinaryOperator.F32_ADD);
            assertThat(((BoundExpression.LocalRead) sum.left()).variable().name())
                    .isEqualTo("a$" + component);
            assertThat(((BoundExpression.LocalRead) sum.right()).variable().name())
                    .isEqualTo("b$" + component);
        }
    }

    @Test
    void scalingMultipliesEachComponentByTheFactorOnTheSideItIsWritten() {
        var statements = functionBody("fn f(a: vec2, s: f32) { let right = a * s; let left = s * a; }");

        assertThat(statements).hasSize(4);
        var rightX = (BoundExpression.Binary) ((BoundStatement.VariableDeclaration) statements.get(0)).initializer();
        assertThat(rightX.operator()).isEqualTo(BoundBinaryOperator.F32_MULTIPLY);
        assertThat(((BoundExpression.LocalRead) rightX.left()).variable().name())
                .isEqualTo("a$x");
        assertThat(((BoundExpression.LocalRead) rightX.right()).variable().name())
                .isEqualTo("s");
        var leftY = (BoundExpression.Binary) ((BoundStatement.VariableDeclaration) statements.get(3)).initializer();
        assertThat(leftY.operator()).isEqualTo(BoundBinaryOperator.F32_MULTIPLY);
        assertThat(((BoundExpression.LocalRead) leftY.left()).variable().name()).isEqualTo("s");
        assertThat(((BoundExpression.LocalRead) leftY.right()).variable().name())
                .isEqualTo("a$y");
    }

    @Test
    void aVectorOperandWithAnEffectIsStoredBeforeTheComponentsAreCombined() {
        var statements = functionBody("fn g() -> f32 { return 2.0; } fn f(a: vec2) { let c = a * g(); }");

        var hidden = (BoundStatement.VariableDeclaration) statements.getFirst();
        assertThat(hidden.variable().kind()).isEqualTo(LocalVariable.LocalKind.HIDDEN);
        assertThat(hidden.initializer()).isInstanceOf(BoundExpression.Call.class);
        var x = (BoundExpression.Binary) ((BoundStatement.VariableDeclaration) statements.get(1)).initializer();
        assertThat(((BoundExpression.LocalRead) x.right()).variable()).isSameAs(hidden.variable());
    }

    @Test
    void aDotProductSumsTheProductsFromTheLeft() {
        var statements = functionBody("fn f(a: vec3, b: vec3) -> f32 { return a.dot(b); }");

        var sum = (BoundExpression.Binary) requireNonNull(((BoundStatement.Return) statements.getFirst()).value());
        assertThat(sum.operator()).isEqualTo(BoundBinaryOperator.F32_ADD);
        assertThat(productNames(sum.right())).isEqualTo("a$z * b$z");
        var firstSum = (BoundExpression.Binary) sum.left();
        assertThat(firstSum.operator()).isEqualTo(BoundBinaryOperator.F32_ADD);
        assertThat(productNames(firstSum.left())).isEqualTo("a$x * b$x");
        assertThat(productNames(firstSum.right())).isEqualTo("a$y * b$y");
    }

    @Test
    void normalizedCallsVectorMathAndReadsTheRegistersRightAfter() {
        var statements = functionBody("fn f(a: vec2) { let n = a.normalized(); }");

        var call = (BoundStatement.VariableDeclaration) statements.get(0);
        var helper = (BoundExpression.BuiltinCall) call.initializer();
        assertThat(helper.function().compilation())
                .isEqualTo(new BuiltinFunction.CompoundHelper(CompilerRuntime.VECTOR_MATH_NORMALIZED_2));
        assertThat(helper.arguments())
                .extracting(argument ->
                        ((BoundExpression.LocalRead) argument).variable().name())
                .containsExactly("a$x", "a$y");
        var read = (BoundStatement.VariableDeclaration) statements.get(1);
        assertThat(read.initializer())
                .isEqualTo(new BoundExpression.RegisterRead(
                        ScalarKind.FLOAT, 0, BuiltinType.F32, read.initializer().span()));
        assertThat(statements.subList(2, 4))
                .extracting(statement -> ((BoundStatement.VariableDeclaration) statement)
                        .variable()
                        .name())
                .containsExactly("n$x", "n$y");
    }

    @Test
    void parseCallsNumbersAndReadsTheRegisterRightAfter() {
        var statements = functionBody("fn f(s: string) { let parsed = f32.parse(s); }");

        var call = (BoundStatement.VariableDeclaration) statements.get(0);
        var helper = (BoundExpression.BuiltinCall) call.initializer();
        assertThat(helper.function().compilation())
                .isEqualTo(new BuiltinFunction.CompoundHelper(CompilerRuntime.NUMBERS_PARSE_F32));
        assertThat(helper.type()).isEqualTo(BuiltinType.I32);
        assertThat(((BoundExpression.LocalRead) helper.arguments().getFirst())
                        .variable()
                        .name())
                .isEqualTo("s");
        var read = (BoundStatement.VariableDeclaration) statements.get(1);
        assertThat(read.initializer())
                .isEqualTo(new BoundExpression.RegisterRead(
                        ScalarKind.FLOAT, 0, BuiltinType.F32, read.initializer().span()));
        assertThat(statements).hasSize(4);
    }

    /// `s.indexOf(t)` stores the index, then makes the tag and the value of the `Option<i32>` from it, `None`
    /// holding zero.
    @Test
    void indexOfStoresTheIndexAndTestsItsSign() {
        var statements = functionBody("fn f(s: string) { let at = s.indexOf(\"a\"); }");

        var stored = (BoundStatement.VariableDeclaration) statements.get(0);
        var search = (BoundExpression.BuiltinCall) stored.initializer();
        assertThat(search.function().compilation())
                .isEqualTo(new BuiltinFunction.Helper(CompilerRuntime.STRING_INDEX_OF));
        assertThat(search.type()).isEqualTo(BuiltinType.I32);
        var tag = (BoundExpression.IfValue) ((BoundStatement.VariableDeclaration) statements.get(1)).initializer();
        var value = (BoundExpression.IfValue) ((BoundStatement.VariableDeclaration) statements.get(2)).initializer();
        var notFound = (BoundExpression.Binary)
                ((BoundCondition.BooleanCondition) tag.arms().getFirst().condition()).head();
        assertThat(notFound.operator()).isEqualTo(BoundBinaryOperator.I32_LESS);
        assertThat(((BoundExpression.LocalRead) notFound.left()).variable()).isSameAs(stored.variable());
        assertThat(tag.arms().getFirst().block().value()).isEqualTo(new BoundExpression.IntegerLiteral(1, tag.span()));
        assertThat(tag.elseBlock().value()).isEqualTo(new BoundExpression.IntegerLiteral(0, tag.span()));
        assertThat(value.arms().getFirst().block().value())
                .isEqualTo(new BoundExpression.IntegerLiteral(0, value.span()));
        assertThat(((BoundExpression.LocalRead) requireNonNull(value.elseBlock().value())).variable())
                .isSameAs(stored.variable());
    }

    @Test
    void theTextFormOfAVectorJoinsTheTextOfItsComponents() {
        var printed = printedValue("{ let v = vec2(1.0, 2.0); print(v); }");

        var join = (BoundExpression.BuiltinCall) printed;
        assertThat(join.arguments())
                .extracting(argument -> argument.getClass().getSimpleName())
                .containsExactly("StringLiteral", "Conversion", "StringLiteral", "Conversion", "StringLiteral");
        assertThat(((BoundExpression.StringLiteral) join.arguments().getFirst()).value())
                .isEqualTo("vec2(");
    }

    @Test
    void aSwitchNeedsAtLeastTwoCases() {
        var span = SourceSpan.emptyAt(0);
        var selector = new BoundExpression.IntegerLiteral(0, span);
        var cases = List.<BoundExpression>of(new BoundExpression.BooleanLiteral(true, span));

        assertThatThrownBy(() -> new BoundExpression.SwitchValue(selector, cases, BuiltinType.BOOL, span))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aSequenceOfOperandsThatAllCompleteIsRejected() {
        var span = SourceSpan.emptyAt(0);
        var operands = List.<BoundExpression>of(new BoundExpression.IntegerLiteral(1, span));

        assertThatThrownBy(() -> Completion.sequence(operands, BuiltinType.I32, span))
                .isInstanceOf(IllegalStateException.class);
    }

    /// Returns the lowered statements of the body of the last function of `text`.
    private static List<BoundStatement> functionBody(String text) {
        return lower(text).functions().getLast().body().statements();
    }

    /// Returns the statements of the scope of the first statement of `statements` (`StatementScopes`), after checking
    /// that the variables it declares for the statements after it, `names`, are declared before it with zero.
    private static List<BoundStatement> statementScope(List<BoundStatement> statements, String... names) {
        var hoisted = statements.subList(0, names.length).stream()
                .map(BoundStatement.VariableDeclaration.class::cast)
                .toList();
        assertThat(hoisted)
                .extracting(declaration -> declaration.variable().name())
                .containsExactly(names);
        assertThat(hoisted)
                .extracting(BoundStatement.VariableDeclaration::initializer)
                .allSatisfy(zero -> assertThat(zero).isInstanceOf(BoundExpression.Literal.class));
        return ((BoundStatement.BlockStatement) statements.get(names.length))
                .block()
                .statements();
    }

    /// Returns `product`, an `f32` product of two locals, as `left * right` with the locals' names.
    private static String productNames(BoundExpression product) {
        var binary = (BoundExpression.Binary) product;
        assertThat(binary.operator()).isEqualTo(BoundBinaryOperator.F32_MULTIPLY);
        return ((BoundExpression.LocalRead) binary.left()).variable().name() + " * "
                + ((BoundExpression.LocalRead) binary.right()).variable().name();
    }

    /// Returns the first lowered `match` in `statements`, looking into their blocks.
    private static BoundStatement.LoweredMatch loweredMatchIn(List<BoundStatement> statements) {
        for (var statement : statements) {
            if (statement instanceof BoundStatement.LoweredMatch match) {
                return match;
            }
            if (statement instanceof BoundStatement.BlockStatement block) {
                return loweredMatchIn(block.block().statements());
            }
        }
        throw new AssertionError("no lowered match in " + statements);
    }

    /// Returns the lowered argument of the `print` that ends the block of `text`.
    private static BoundExpression printedValue(String text) {
        var block = ((BoundStatement.BlockStatement) lower(text).statements().getFirst()).block();
        var print = (BoundStatement.ExpressionStatement) block.statements().getLast();
        return ((BoundExpression.Print) print.expression()).argument();
    }

    private static BoundModule lower(String text) {
        return lower(text, GlobalScope.EMPTY);
    }

    private static BoundModule lower(String text, GlobalScope globals) {
        var source = new SourceText("test.script", text);
        var bag = new DiagnosticBag(source);
        var module = Checker.check(Parser.parse(source, Lexer.tokenize(source, bag), bag), "test", globals, bag);
        // Unreachable code is a warning, which some cases have on purpose.
        assertThat(bag.hasErrors()).isFalse();
        return Lowerer.lower(module, globals.javaClasses().structRecords(), CompilerSettings.PRODUCTION);
    }
}
