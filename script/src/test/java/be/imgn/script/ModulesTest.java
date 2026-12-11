package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.assertj.core.api.Assertions.tuple;

import be.imgn.script.internal.runtime.VmInvariants;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntSupplier;
import java.util.function.IntUnaryOperator;
import org.junit.jupiter.api.Test;

/// Modules that import others through the API (milestone 6 design 6): loading in order, traps across modules,
/// and what a failed importer leaves behind. What an importer installs against is [InterfaceFingerprintTest]'s.
class ModulesTest {

    private final List<String> printed = new ArrayList<>();
    private final Engine engine = Engine.create();
    private final Vm vm = engine.newVm(printed::add);

    @Test
    void modulesLoadedInOrderUseWhatTheOthersExport() {
        vm.load(Source.of("combat.script", """
                export var hits = 0;
                export fn hit(damage: i32) -> i32 {
                    hits += 1;
                    return damage * 2;
                }
                """));
        vm.load(Source.of("game.script", """
                import combat;
                from combat import hit;
                print(combat.hit(1) + hit(2));
                export fn hitsSoFar() -> i32 { return combat.hits; }
                """));

        assertThat(printed).containsExactly("6");
        assertThat(vm.function("game", "hitsSoFar", IntSupplier.class).getAsInt())
                .isEqualTo(2);
        assertThat(vm.function("combat", "hit", IntUnaryOperator.class).applyAsInt(4))
                .isEqualTo(8);
        assertThat(vm.function("game", "hitsSoFar", IntSupplier.class).getAsInt())
                .isEqualTo(3);
        VmInvariants.check(vm);
    }

    @Test
    void aModuleCompiledAgainstTheDefinitionsInstallsLater() {
        vm.load(Source.of("combat.script", "export fn hit(damage: i32) -> i32 { return damage * 2; }"));
        var game = engine.compile(Source.of("game.script", "import combat;\nprint(combat.hit(3));"), vm.definitions());

        vm.install(game);

        assertThat(printed).containsExactly("6");
    }

    /// An importer whose initialiser traps after it gave a list to an installed module, which keeps it: the list is
    /// left with exactly one holder, the keeper's variable (milestone 6 design 2.5).
    @Test
    void aFailedImporterLeavesTheListItGaveAwayWithOneHolder() {
        vm.load(Source.of("keeper.script", """
                var kept: List<i32> = [];
                export fn keep(items: List<i32>) { kept = items; }
                export fn total() -> i32 {
                    var sum = 0;
                    for item in kept { sum += item; }
                    return sum;
                }
                """));

        var trap = catchThrowableOfType(ScriptTrap.class, () -> vm.load(Source.of("game.script", """
                import keeper;
                var mine = [1, 2, 3];
                keeper.keep(mine);
                print(10 / (mine.length - 3));
                """)));

        assertThat(trap.kind()).isEqualTo(TrapKind.INTEGER_DIVISION_BY_ZERO);
        assertThat(trap.moduleName()).isEqualTo("game");
        VmInvariants.check(vm);
        assertThat(vm.function("keeper", "total", IntSupplier.class).getAsInt()).isEqualTo(6);
        VmInvariants.check(vm);
    }

    /// `vm.function` finds the exported functions of a module that exports every kind of declaration, and only
    /// them: an exported constant of a function type or variable is not a function the host can call.
    @Test
    void theHostCallsTheExportedFunctionsOfAModuleThatExportsEveryKind() {
        vm.load(Source.of("combat.script", """
                export struct Hit { damage: i32 }
                export enum Outcome { Missed, Struck(i32) }
                export fn strike(damage: i32) -> i32 {
                    return match roll(Hit { damage: damage }) {
                        Outcome.Missed => 0,
                        Outcome.Struck(value) => value,
                    };
                }
                fn roll(hit: Hit) -> Outcome {
                    if hit.damage > 0 { return Outcome.Struck(hit.damage + BONUS); }
                    return Outcome.Missed;
                }
                export const BONUS = 1;
                export const picked: fn(i32) -> i32 = strike;
                export let base = 3;
                export var count = 0;
                """));

        assertThat(vm.function("combat", "strike", IntUnaryOperator.class).applyAsInt(2))
                .isEqualTo(3);
        assertThat(vm.call("combat", "strike", 0)).isEqualTo(0);
        for (var name : List.of("Hit", "Outcome", "BONUS", "picked", "base", "count", "roll")) {
            assertThatThrownBy(() -> vm.function("combat", name, IntUnaryOperator.class))
                    .as(name)
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    /// A trap inside another module's function names that module, and the importer's frame is below it.
    @Test
    void aTrapInAnImportedFunctionNamesItsModule() {
        vm.load(Source.of("combat.script", """
                export fn split(total: i32, parts: i32) -> i32 {
                    return total / parts;
                }
                """));
        vm.load(Source.of("game.script", """
                import combat;
                export fn share(parts: i32) -> i32 {
                    return combat.split(12, parts);
                }
                """));

        var trap = catchThrowableOfType(
                ScriptTrap.class,
                () -> vm.function("game", "share", IntUnaryOperator.class).applyAsInt(0));

        assertThat(trap.kind()).isEqualTo(TrapKind.INTEGER_DIVISION_BY_ZERO);
        assertThat(trap.moduleName()).isEqualTo("combat");
        assertThat(trap.scriptStackTrace())
                .extracting(ScriptStackFrame::moduleName, ScriptStackFrame::functionName, ScriptStackFrame::line)
                .containsExactly(tuple("combat", "split", 2), tuple("game", "share", 3));
        VmInvariants.check(vm);
    }

    /// An importer whose initialiser traps changes nothing of the module it imports.
    @Test
    void anImportedModuleStillWorksAfterAnImporterFailed() {
        vm.load(Source.of("combat.script", """
                export var hits = 0;
                export fn hit() -> i32 { hits += 1; return hits; }
                """));

        assertThatThrownBy(() -> vm.load(Source.of("game.script", "import combat;\ncombat.hit();\nprint(1 / 0);")))
                .isInstanceOf(ScriptTrap.class);

        assertThat(vm.function("combat", "hit", IntSupplier.class).getAsInt()).isEqualTo(2);
        vm.load(Source.of("game.script", "import combat;\nprint(combat.hit());"));
        assertThat(printed).containsExactly("3");
        VmInvariants.check(vm);
    }

    /// A function value of a module whose initialiser trapped, stored into another module's variable, then called:
    /// `function unavailable`, naming the failed module (milestone 6 design 2.5, 3.3).
    @Test
    void theFunctionOfAFailedModuleIsUnavailableToTheModuleThatKeptIt() {
        vm.load(Source.of("keeper.script", """
                var kept: fn() -> i32 = fn() => 0;
                export fn keep(f: fn() -> i32) { kept = f; }
                export fn run() -> i32 { return kept(); }
                """));
        assertThatThrownBy(() -> vm.load(Source.of("failing.script", """
                import keeper;
                fn seven() -> i32 { return 7; }
                keeper.keep(seven);
                print(1 / 0);
                """))).isInstanceOf(ScriptTrap.class);

        var trap = catchThrowableOfType(
                ScriptTrap.class,
                () -> vm.function("keeper", "run", IntSupplier.class).getAsInt());

        assertThat(trap.kind()).isEqualTo(TrapKind.FUNCTION_UNAVAILABLE);
        assertThat(trap.moduleName()).isEqualTo("failing");
        VmInvariants.check(vm);
    }
}
