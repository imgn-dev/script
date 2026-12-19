package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntUnaryOperator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.EnumSource;

/// A trap's position (`docs/design/05-06-traps.md` 5.6): the span of the expression that trapped, in the source it
/// lies in, for every frame, and the trap as a diagnostic, whatever raised it.
@ParameterizedClass
@EnumSource(Metering.class)
class TrapPositionsTest {

    private final Metering metering;
    private final List<String> printed = new ArrayList<>();
    private final Vm vm;

    TrapPositionsTest(Metering metering) {
        this.metering = metering;
        vm = metering.builder()
                .defineFunction("check", IntUnaryOperator.class, value -> {
                    if (value < 0) {
                        throw new HostFunctionException("no monster has " + value + " health");
                    }
                    return value;
                })
                .build()
                .newVm(printed::add);
    }

    @Test
    void aTrapOfAModulesTopLevelCodeDuringItsInstallationIsADiagnosticAtItsExpression() {
        var source = Source.of("rules/arena.script", "let rewards = [10, 20];\nlet pick = 3;\nprint(rewards[pick]);");

        var trap = catchThrowableOfType(ScriptTrap.class, () -> vm.load(source));

        assertThat(trap.kind()).isEqualTo(TrapKind.INDEX_OUT_OF_BOUNDS);
        assertThat(trap.moduleName()).isEqualTo("rules.arena");
        assertThat(trap.location()).contains(new SourceLocation("rules/arena.script", 3, 7, 44, 57));
        assertThat(trap.render()).startsWith("rules/arena.script:3:7: index out of bounds\n");
        assertThat(trap.diagnostic("ARENA01").orElseThrow().render()).isEqualTo("""
                error[ARENA01]: index out of bounds
                 --> rules/arena.script:3:7
                  |
                3 | print(rewards[pick]);
                  |       ^^^^^^^^^^^^^
                """);
    }

    @Test
    void aTrapInAFunctionOfAnImportedModuleLiesInThatModulesSource() {
        vm.load(Source.of("monsters/skeleton.script", "export fn hit(hp: i32) -> i32 {\n    return 100 / hp;\n}"));

        var trap = catchThrowableOfType(
                ScriptTrap.class,
                () -> vm.load(Source.of("game.script", "import monsters.skeleton;\nprint(skeleton.hit(0));")));

        // The fault lies in the imported module, not in the one being installed, which the outer frame names.
        assertThat(trap.moduleName()).isEqualTo("monsters.skeleton");
        assertThat(trap.scriptStackTrace())
                .map(ScriptStackFrame::toString)
                .containsExactly("hit (monsters/skeleton.script:2:16)", "<module initialiser> (game.script:2:7)");
        assertThat(trap.scriptStackTrace())
                .map(ScriptStackFrame::moduleName)
                .containsExactly("monsters.skeleton", "game");
        var error = trap.diagnostic("GAME01").orElseThrow();
        assertThat(error.location()).isEqualTo(new SourceLocation("monsters/skeleton.script", 2, 16, 47, 48));
        assertThat(error.sourceLine()).isEqualTo("    return 100 / hp;");
        assertThat(error.message()).isEqualTo("integer division by zero");
        assertThat(error.code()).isEqualTo("GAME01");
    }

    @Test
    void twoFaultingExpressionsOnOneLineHaveTheirOwnColumns() {
        vm.load(Source.of("same.script", """
                export fn pick(i: i32, d: i32) -> i32 {
                    let xs = [1, 2, 3];
                    return xs[i] + 100 / d;
                }
                """));

        var index = catchThrowableOfType(ScriptTrap.class, () -> vm.call("same", "pick", 5, 1));
        var division = catchThrowableOfType(ScriptTrap.class, () -> vm.call("same", "pick", 0, 0));

        assertThat(index.kind()).isEqualTo(TrapKind.INDEX_OUT_OF_BOUNDS);
        assertThat(index.scriptStackTrace()).map(ScriptStackFrame::toString).containsExactly("pick (same.script:3:12)");
        assertThat(index.location().orElseThrow().endOffset()
                        - index.location().orElseThrow().startOffset())
                .isEqualTo("xs[i]".length());
        assertThat(division.kind()).isEqualTo(TrapKind.INTEGER_DIVISION_BY_ZERO);
        assertThat(division.scriptStackTrace())
                .map(ScriptStackFrame::toString)
                .containsExactly("pick (same.script:3:24)");
    }

    @Test
    void aHostFunctionsExceptionIsAtTheCall() {
        var trap = catchThrowableOfType(
                ScriptTrap.class,
                () -> vm.load(Source.of("spawn.script", "let health = -5;\nprint(1 + check(health));")));

        assertThat(trap.kind()).isEqualTo(TrapKind.JAVA_EXCEPTION);
        assertThat(trap.diagnostic("SPAWN01").orElseThrow().render()).isEqualTo("""
                error[SPAWN01]: no monster has -5 health
                 --> spawn.script:2:11
                  |
                2 | print(1 + check(health));
                  |           ^^^^^^^^^^^^^
                """);
    }

    /// A recursion that does not end traps `call depth exceeded`: counted by a metered engine, at the call's
    /// bytecode index; in an unmetered one made from the stack overflow, whose frames have lines only, so each
    /// frame spans the calls on its line.
    @Test
    void aRunawayRecursionsFramesStandAtTheirCalls() {
        var source = "fn fib(n: i32) -> i32 {\n    return fib(n - 1) + fib(n - 2);\n}\nprint(fib(3));";

        var trap = catchThrowableOfType(ScriptTrap.class, () -> vm.load(Source.of("fib.script", source)));

        assertThat(trap.kind()).isEqualTo(TrapKind.CALL_DEPTH_EXCEEDED);
        var frame = trap.scriptStackTrace().getFirst();
        assertThat(frame).hasToString("fib (fib.script:2:12)");
        var location = frame.location();
        var expected = metering == Metering.METERED ? "fib(n - 1)" : "fib(n - 1) + fib(n - 2)";
        assertThat(source.substring(location.startOffset(), location.endOffset()))
                .isEqualTo(expected);
        assertThat(trap.diagnostic("FIB01"))
                .map(Diagnostic::sourceLine)
                .contains("    return fib(n - 1) + fib(n - 2);");
    }

    /// A trap made from a stack overflow whose frames' unit is not found, such as a snippet's, every snippet's
    /// loader having one name, has frames at their lines only, and no diagnostic.
    @Test
    void aStackOverflowsFrameWhoseUnitIsNotFoundHasItsLineOnly() {
        var overflow = new StackOverflowError();
        overflow.setStackTrace(new StackTraceElement[] {
            new StackTraceElement("script:<snippet>", null, null, "script.$snippet", "$snippet", "<snippet>", 2)
        });

        var trap = new ScriptTrap(TrapKind.CALL_DEPTH_EXCEEDED, overflow, _ -> null);

        assertThat(trap.moduleName()).isEqualTo("<snippet>");
        assertThat(trap.location()).contains(new SourceLocation("<snippet>", 2, 1, 0, 0));
        assertThat(trap.diagnostic("DOWN01")).isEmpty();
    }

    @Test
    void aTrapWithoutAScriptFrameHasNoPositionAndNoDiagnostic() {
        var trap = new ScriptTrap(TrapKind.INVALID_ARGUMENT);

        assertThat(trap.location()).isEmpty();
        assertThat(trap.diagnostic("NONE01")).isEmpty();
        assertThat(trap.render()).isEqualTo("invalid argument\n");
        assertThatThrownBy(() -> trap.diagnostic(" "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("a diagnostic needs a code");
    }

    /// A metered loop's charge at its head lies in no expression: the trap has the position of the loop.
    @Test
    void aBudgetTrapAtALoopsHeadIsAtTheLoop() {
        if (metering == Metering.UNMETERED) {
            return;
        }
        vm.setLimits(ResourceLimits.DEFAULT.withExecutionBudget(10_000));

        var trap = catchThrowableOfType(
                ScriptTrap.class,
                () -> vm.load(Source.of("spin.script", "var turns = 0;\nwhile turns >= 0 {\n    turns += 1;\n}")));

        assertThat(trap.kind()).isEqualTo(TrapKind.EXECUTION_BUDGET_EXCEEDED);
        assertThat(trap.location().orElseThrow())
                .extracting(SourceLocation::line, SourceLocation::column)
                .containsExactly(2, 1);
    }
}
