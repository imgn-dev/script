package be.imgn.script.internal.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import be.imgn.script.Engine;
import be.imgn.script.ScriptStackFrame;
import be.imgn.script.ScriptTrap;
import be.imgn.script.Source;
import be.imgn.script.TrapKind;
import org.junit.jupiter.api.Test;

class ScriptStacksTest {

    @Test
    void keepsOnlyFramesOfScriptClassLoaders() {
        var stackTrace = new StackTraceElement[] {
            new StackTraceElement("app", null, null, "be.imgn.Helper", "divide", "Helper.java", 10),
            new StackTraceElement("script:combat", null, null, "script.combat", "$initialize", "combat.script", 3),
            new StackTraceElement("script:combat", null, null, "script.combat", "update", "combat.script", 7),
            new StackTraceElement("app", null, null, "be.imgn.Game", "main", "Game.java", 20)
        };

        assertThat(ScriptStacks.scriptFrames(stackTrace))
                .containsExactly(
                        new ScriptStackFrame("combat", "combat.script", "<module initialiser>", 3),
                        new ScriptStackFrame("combat", "combat.script", "update", 7));
    }

    @Test
    void initializerPartsAndVariableInitializersAreTheModuleInitializer() {
        var stackTrace = new StackTraceElement[] {
            new StackTraceElement("script:combat", null, null, "script.combat", "$init$score", "combat.script", 4),
            new StackTraceElement(
                    "script:combat", null, null, "script.combat", "$initialize$part2", "combat.script", 4),
            new StackTraceElement("script:combat", null, null, "script.combat", "$initialize", "combat.script", 1)
        };

        assertThat(ScriptStacks.scriptFrames(stackTrace))
                .extracting(ScriptStackFrame::functionName)
                .containsExactly("<module initialiser>", "<module initialiser>", "<module initialiser>");
    }

    @Test
    void aSnippetsFramesNameTheSnippetAsModuleAndFunction() {
        var stackTrace = new StackTraceElement[] {
            new StackTraceElement("script:<snippet>", null, null, "script.$snippet", "$snippet", "<snippet>", 2)
        };

        assertThat(ScriptStacks.scriptFrames(stackTrace))
                .containsExactly(new ScriptStackFrame("<snippet>", "<snippet>", "<snippet>", 2));
    }

    /// A struct-returning function is a method of its own, whose frame names the function and the line of the trap,
    /// and the initialiser of a struct module variable, a method of its own called by the module initialiser, is
    /// named as the module initialiser too (milestone 4 design 7.4).
    @Test
    void aTrapInsideAStructReturningFunctionShowsItsFrames() {
        var vm = Engine.create().newVm(_ -> {});
        var source = """
                struct Split { whole: i32, rest: f32, label: string }
                fn split(n: i32, by: i32) -> Split {
                    let whole = n / by;
                    return Split { whole: whole, rest: 0.5, label: "split" };
                }
                fn halve(n: i32) -> Split { return split(n, n - n); }
                var parts = halve(3);
                """;

        var trap = catchThrowableOfType(ScriptTrap.class, () -> vm.load(Source.of("split.script", source)));

        assertThat(trap.kind()).isEqualTo(TrapKind.INTEGER_DIVISION_BY_ZERO);
        assertThat(trap.scriptStackTrace())
                .containsExactly(
                        new ScriptStackFrame("split", "split.script", "split", 3),
                        new ScriptStackFrame("split", "split.script", "halve", 6),
                        new ScriptStackFrame("split", "split.script", "<module initialiser>", 7),
                        new ScriptStackFrame("split", "split.script", "<module initialiser>", 7));
    }

    /// A trap in an arm of a `match` reports the arm's line, not the line of the `match` or of its decision tree.
    @Test
    void aTrapInAnArmOfAMatchShowsTheArmsLine() {
        var vm = Engine.create().newVm(_ -> {});
        var source = """
                fn share(n: i32, parts: i32) -> i32 {
                    return match n {
                        0 => 0,
                        x if x > 100 => x / 100,
                        x => x / parts,
                    };
                }
                print(share(7, 0));
                """;

        var trap = catchThrowableOfType(ScriptTrap.class, () -> vm.load(Source.of("share.script", source)));

        assertThat(trap.kind()).isEqualTo(TrapKind.INTEGER_DIVISION_BY_ZERO);
        assertThat(trap.scriptStackTrace())
                .containsExactly(
                        new ScriptStackFrame("share", "share.script", "share", 5),
                        new ScriptStackFrame("share", "share.script", "<module initialiser>", 8));
    }

    /// A method `m` of a type `T` is the static method `T$m`, whose frame names it `T.m` (milestone 4 design 7.10).
    @Test
    void aTrapInAMethodShowsTheMethodThroughItsType() {
        var vm = Engine.create().newVm(_ -> {});
        var source = """
                struct Money {
                    cents: i32
                    fn dollars(self) -> i32 {
                        return self.cents / (self.cents - self.cents);
                    }
                }
                fn total(m: Money) -> i32 { return m.dollars(); }
                print(total(Money { cents: 250 }));
                """;

        var trap = catchThrowableOfType(ScriptTrap.class, () -> vm.load(Source.of("money.script", source)));

        assertThat(trap.kind()).isEqualTo(TrapKind.INTEGER_DIVISION_BY_ZERO);
        assertThat(trap.scriptStackTrace())
                .containsExactly(
                        new ScriptStackFrame("money", "money.script", "Money.dollars", 4),
                        new ScriptStackFrame("money", "money.script", "total", 7),
                        new ScriptStackFrame("money", "money.script", "<module initialiser>", 8));
    }

    /// An operator definition of a type `T` is the static method `T$operator$name$k`, whose frame names it
    /// `T.operator /` (milestone 4 design 7.10).
    @Test
    void aTrapInAnOperatorShowsTheOperatorThroughItsType() {
        var vm = Engine.create().newVm(_ -> {});
        var source = """
                struct Money {
                    cents: i32
                    operator +(self, other: Money) -> Money { return other; }
                    operator /(self, parts: i32) -> Money {
                        return Money { cents: self.cents / parts };
                    }
                }
                fn share(m: Money) -> Money { return m / 0; }
                print(share(Money { cents: 250 }).cents);
                """;

        var trap = catchThrowableOfType(ScriptTrap.class, () -> vm.load(Source.of("money.script", source)));

        assertThat(trap.kind()).isEqualTo(TrapKind.INTEGER_DIVISION_BY_ZERO);
        assertThat(trap.scriptStackTrace())
                .containsExactly(
                        new ScriptStackFrame("money", "money.script", "Money.operator /", 5),
                        new ScriptStackFrame("money", "money.script", "share", 8),
                        new ScriptStackFrame("money", "money.script", "<module initialiser>", 9));
    }
}
