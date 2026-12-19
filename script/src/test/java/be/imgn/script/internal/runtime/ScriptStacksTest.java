package be.imgn.script.internal.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import be.imgn.script.Engine;
import be.imgn.script.ScriptStackFrame;
import be.imgn.script.ScriptTrap;
import be.imgn.script.Source;
import be.imgn.script.SourceLocation;
import be.imgn.script.TrapKind;
import be.imgn.script.Vm;
import be.imgn.script.internal.ApiAccess;
import java.util.List;
import org.junit.jupiter.api.Test;

class ScriptStacksTest {

    /// A module whose exported function `spread`, declared on line 2, takes a [ThrowingSpot] and divides by its
    /// `i32` argument on line 4, in the function `share` of line 1.
    private static final String SPREAD = """
            fn share(n: i32) -> i32 { return 10 / n; }
            export fn spread(
                spot: ThrowingSpot, n: i32) -> f32 {
                return spot.y + f32(share(n));
            }
            """;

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
                        lineFrame("combat", "combat.script", "<module initialiser>", 3),
                        lineFrame("combat", "combat.script", "update", 7));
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
                .containsExactly(lineFrame("<snippet>", "<snippet>", "<snippet>", 2));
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
        assertThat(lines(trap.scriptStackTrace()))
                .containsExactly(
                        lineFrame("split", "split.script", "split", 3),
                        lineFrame("split", "split.script", "halve", 6),
                        lineFrame("split", "split.script", "<module initialiser>", 7),
                        lineFrame("split", "split.script", "<module initialiser>", 7));
    }

    /// A map's insertion helper `$slot$n` (milestone 5 design 5.3) has no line of its own: a trap inside it, here
    /// an insertion into a pinned map, shows at the line of the store that called it, and no frame of the helper.
    @Test
    void aTrapInsideAMapHelperShowsAtTheLineThatCalledIt() {
        var vm = Engine.create().newVm(_ -> {});
        var source = """
                var groups: Map<i32, List<i32>> = [1: [1]];
                fn store(key: i32) {
                    groups[key] = [key];
                }
                for key, var group in groups {
                    store(2);
                }
                """;

        var trap = catchThrowableOfType(ScriptTrap.class, () -> vm.load(Source.of("maps.script", source)));

        assertThat(trap.kind()).isEqualTo(TrapKind.COLLECTION_MODIFIED_DURING_ITERATION);
        assertThat(lines(trap.scriptStackTrace()))
                .containsExactly(
                        lineFrame("maps", "maps.script", "store", 3),
                        lineFrame("maps", "maps.script", "<module initialiser>", 6));
    }

    /// A collection's text helper `$text$n` (milestone 5 design 5.3) calls the `toString` of struct elements: a trap
    /// in one shows the `toString` at its line, then the line of the expression whose text form called it, and no
    /// frame of the helpers, of the outer list's or the inner one's.
    @Test
    void aTrapInAToStringCalledByATextFormShowsTheLineOfTheTextForm() {
        var vm = Engine.create().newVm(_ -> {});
        var source = """
                struct Share {
                    n: i32,
                    fn toString(self) -> string { return "${10 / self.n}"; }
                }
                fn show(shares: List<List<Share>>) {
                    print("shares: ${shares}");
                }
                show([[Share { n: 2 }, Share { n: 0 }]]);
                """;

        var trap = catchThrowableOfType(ScriptTrap.class, () -> vm.load(Source.of("shares.script", source)));

        assertThat(trap.kind()).isEqualTo(TrapKind.INTEGER_DIVISION_BY_ZERO);
        assertThat(lines(trap.scriptStackTrace()))
                .containsExactly(
                        lineFrame("shares", "shares.script", "Share.toString", 3),
                        lineFrame("shares", "shares.script", "show", 6),
                        lineFrame("shares", "shares.script", "<module initialiser>", 8));
    }

    @Test
    void leavesOutTheFramesOfCollectionHelpers() {
        var stackTrace = new StackTraceElement[] {
            new StackTraceElement("script:maps", null, null, "script.maps", "$slot$1", "maps.script", -1),
            new StackTraceElement("script:maps", null, null, "script.maps", "$find$2", "maps.script", -1),
            new StackTraceElement("script:maps", null, null, "script.maps", "$equals$3", "maps.script", -1),
            new StackTraceElement("script:maps", null, null, "script.maps", "$text$4", "maps.script", -1),
            new StackTraceElement("script:maps", null, null, "script.maps", "store", "maps.script", 3)
        };

        assertThat(ScriptStacks.scriptFrames(stackTrace)).containsExactly(lineFrame("maps", "maps.script", "store", 3));
    }

    /// The host calls a function taking a struct through its host bridge `spread$host` (milestone 4 design 8.3):
    /// a trap inside the function shows its frames, and no frame of the bridge, through a typed entry point and
    /// through a boxed call.
    @Test
    void aTrapInsideABridgedFunctionShowsNoFrameOfTheBridge() {
        var vm = Engine.builder().declareStruct(ThrowingSpot.class).build().newVm(_ -> {});
        vm.load(Source.of("spots.script", SPREAD));
        var spread = entryPoint(vm, "spots", "spread", Spread.class);

        var trap = catchThrowableOfType(ScriptTrap.class, () -> spread.spread(new ThrowingSpot(1, 2), 0));
        var boxedTrap =
                catchThrowableOfType(ScriptTrap.class, () -> vm.call("spots", "spread", new ThrowingSpot(1, 2), 0));

        for (var each : List.of(trap, boxedTrap)) {
            assertThat(each.kind()).isEqualTo(TrapKind.INTEGER_DIVISION_BY_ZERO);
            assertThat(lines(each.scriptStackTrace()))
                    .containsExactly(
                            lineFrame("spots", "spots.script", "share", 1),
                            lineFrame("spots", "spots.script", "spread", 4));
        }
    }

    /// A trap raised in a host bridge itself, by a record's accessor, shows the bridge as its function, at the line
    /// of the function's declaration (milestone 4 design 8.3).
    @Test
    void aTrapOfAnAccessorInABridgeShowsTheFunctionAtItsDeclaration() {
        var vm = Engine.builder().declareStruct(ThrowingSpot.class).build().newVm(_ -> {});
        vm.load(Source.of("spots.script", SPREAD));
        var spread = entryPoint(vm, "spots", "spread", Spread.class);

        var trap = catchThrowableOfType(ScriptTrap.class, () -> spread.spread(new ThrowingSpot(-1, 2), 1));
        var boxedTrap =
                catchThrowableOfType(ScriptTrap.class, () -> vm.call("spots", "spread", new ThrowingSpot(-1, 2), 1));

        for (var each : List.of(trap, boxedTrap)) {
            assertThat(each.kind()).isEqualTo(TrapKind.JAVA_EXCEPTION);
            assertThat(each.getCause()).isExactlyInstanceOf(IllegalStateException.class);
            assertThat(lines(each.scriptStackTrace())).containsExactly(lineFrame("spots", "spots.script", "spread", 2));
        }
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
        assertThat(lines(trap.scriptStackTrace()))
                .containsExactly(
                        lineFrame("share", "share.script", "share", 5),
                        lineFrame("share", "share.script", "<module initialiser>", 8));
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
        assertThat(lines(trap.scriptStackTrace()))
                .containsExactly(
                        lineFrame("money", "money.script", "Money.dollars", 4),
                        lineFrame("money", "money.script", "total", 7),
                        lineFrame("money", "money.script", "<module initialiser>", 8));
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
        assertThat(lines(trap.scriptStackTrace()))
                .containsExactly(
                        lineFrame("money", "money.script", "Money.operator /", 5),
                        lineFrame("money", "money.script", "share", 8),
                        lineFrame("money", "money.script", "<module initialiser>", 9));
    }

    /// A lambda's method is named after its enclosing function's, `$lambda$` and its ordinal, and its frame
    /// names it `.<lambda>` after its enclosing function, once per level of nesting (milestone 6 design 8); a
    /// direct lambda of a snippet is a method `$snippet$lambda$n` of the snippet's class.
    @Test
    void aLambdasFrameNamesItsEnclosingFunction() {
        var stackTrace = new StackTraceElement[] {
            frame("update$lambda$1$lambda$2"),
            frame("update$lambda$1"),
            frame("$initialize$lambda$3"),
            frame("Money$dollars$lambda$1"),
            frame("Money$operator$divide$1$lambda$2"),
            frame("$snippet$lambda$1"),
            frame("update")
        };

        assertThat(ScriptStacks.scriptFrames(stackTrace))
                .extracting(ScriptStackFrame::functionName)
                .containsExactly(
                        "update.<lambda>.<lambda>",
                        "update.<lambda>",
                        "<module initialiser>.<lambda>",
                        "Money.dollars.<lambda>",
                        "Money.operator /.<lambda>",
                        "<snippet>.<lambda>",
                        "update");
    }

    /// A declared handler's method `on$PATH$N` is named `on` and its event's path, the path's `$` back to `.`,
    /// whatever its ordinal; its lambdas after it (milestone 6 design 9.2). The event bridge unit's frames are
    /// left out.
    @Test
    void aHandlersFrameNamesItsEvent() {
        var stackTrace = new StackTraceElement[] {
            frame("on$player$enteredArea$2$lambda$1"),
            frame("on$player$enteredArea$2"),
            new StackTraceElement(
                    "script:" + ScriptStacks.EVENT_BRIDGE_UNIT_NAME,
                    null,
                    null,
                    "script.$events",
                    "dispatch$0",
                    null,
                    -1),
            frame("on$tick$1"),
            frame("update")
        };

        assertThat(ScriptStacks.scriptFrames(stackTrace))
                .extracting(ScriptStackFrame::functionName)
                .containsExactly("on player.enteredArea.<lambda>", "on player.enteredArea", "on tick", "update");
    }

    /// A trap in a lambda inside a lambda shows a frame for each, then the function that called the outer one,
    /// all attributed to the module whose source holds them.
    @Test
    void aTrapInANestedLambdaShowsEachLambdasFrame() {
        var vm = Engine.create().newVm(_ -> {});
        var source = """
                fn update(divisor: i32) -> i32 {
                    let outer = fn(x: i32) -> i32 {
                        let inner = fn(y: i32) => y / divisor;
                        return inner(x);
                    };
                    return outer(1);
                }
                print(update(0));
                """;

        var trap = catchThrowableOfType(ScriptTrap.class, () -> vm.load(Source.of("combat.script", source)));

        assertThat(trap.kind()).isEqualTo(TrapKind.INTEGER_DIVISION_BY_ZERO);
        assertThat(lines(trap.scriptStackTrace()))
                .containsExactly(
                        lineFrame("combat", "combat.script", "update.<lambda>.<lambda>", 3),
                        lineFrame("combat", "combat.script", "update.<lambda>", 4),
                        lineFrame("combat", "combat.script", "update", 6),
                        lineFrame("combat", "combat.script", "<module initialiser>", 8));
    }

    /// Returns a frame at line `line` of `sourceName` alone, as one from a stack trace element is.
    private static ScriptStackFrame lineFrame(String moduleName, String sourceName, String functionName, int line) {
        return new ScriptStackFrame(moduleName, functionName, new SourceLocation(sourceName, line, 1, 0, 0));
    }

    /// Returns `frames` at their lines alone: what this class checks is how frames are chosen and named.
    private static List<ScriptStackFrame> lines(List<ScriptStackFrame> frames) {
        return frames.stream()
                .map(frame -> lineFrame(frame.moduleName(), frame.sourceName(), frame.functionName(), frame.line()))
                .toList();
    }

    private static StackTraceElement frame(String methodName) {
        return new StackTraceElement("script:combat", null, null, "script.combat", methodName, "combat.script", 1);
    }

    /// Returns an entry point into the exported function `functionName` of the module `moduleName` of `vm` through
    /// `functionalInterface`, made as `vm.function` makes it but without its check of a host interface: the
    /// interfaces of this package are not host interfaces, since the module does not export it.
    private static <F> F entryPoint(Vm vm, String moduleName, String functionName, Class<F> functionalInterface) {
        var method = functionalInterface.getMethods()[0];
        return ApiAccess.factory().runtimeOf(vm).function(moduleName, functionName, functionalInterface, method);
    }

    /// A host interface taking the record [ThrowingSpot], declared as a struct, and an `i32`.
    public interface Spread {
        float spread(ThrowingSpot spot, int n);
    }
}
