package be.imgn.script.internal.runtime;

import static be.imgn.script.internal.runtime.SnippetUnloadingTest.collectUntil;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.Engine;
import be.imgn.script.Resolution;
import be.imgn.script.ScriptTrap;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.Vm;
import be.imgn.script.internal.ApiAccess;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.IntSupplier;
import java.util.function.IntUnaryOperator;
import org.junit.jupiter.api.Test;

/// The units of the versions a reload replaces unload (milestone 7 design 11.5 phase 4, 21): once the reload is
/// done, nothing the VM, the host's handles or the values Java holds reach leads to the old classes, except
/// through traps that throw `function unavailable` and name no class. The waits for the collector are bounded.
class ReloadUnloadingTest {

    @Test
    void theReplacedVersionsUnitUnloadsWhileTheVmAndItsHandlesLive() throws InterruptedException {
        var vm = Engine.create().newVm(_ -> {});
        vm.defineFunction("roll", IntUnaryOperator.class, sides -> sides);
        vm.permitReplacement("roll", "m");
        vm.load(Source.of("m.script", """
                export global fn twice(n: i32) -> i32 { return n * 2; }
                export global fn gone() -> i32 { return 1; }
                export global var level = 3;
                export global fn roll(sides: i32) -> i32 { return sides * 10; }
                export fn kept() -> i32 { return level; }
                export fn removed() -> i32 { return 0; }
                export let held = [twice, roll];
                export let other = gone;
                """));
        vm.load(Source.of(
                "u.script", "import m;\nexport let value = twice;\nexport fn use() -> i32 { return level; }"));
        var twice = vm.snippet("twice(2)", IntSupplier.class);
        var roll = vm.snippet("roll(2)", IntSupplier.class);
        var level = vm.variable("level");
        var kept = vm.function("m", "kept", IntSupplier.class);
        var removed = vm.function("m", "removed", IntSupplier.class);
        var old = new WeakReference<ClassLoader>(loaderOf(vm, "m"));

        vm.reload(List.of(Source.of("m.script", """
                export global fn twice(n: i32) -> i32 { return n * 3; }
                export global var level = 3;
                export global fn roll(sides: i32) -> i32 { return sides * 100; }
                export fn kept() -> i32 { return level + 1; }
                export let held = [twice, roll];
                """)), _ -> Resolution.drop());

        assertThat(collectUntil(() -> old.get() == null))
                .as("the replaced version's class loader should be collected")
                .isTrue();
        assertThat(twice.getAsInt()).isEqualTo(6);
        assertThat(roll.getAsInt()).isEqualTo(200);
        assertThat(level.get()).isEqualTo(3);
        assertThat(kept.getAsInt()).isEqualTo(4);
        assertThatThrownBy(removed::getAsInt)
                .isInstanceOfSatisfying(
                        ScriptTrap.class, trap -> assertThat(trap.getMessage()).contains("unavailable"));
        assertThat(vm.call("u", "use")).isEqualTo(3);
        VmInvariants.checkAfterReload(vm);
    }

    @Test
    void aRetiredPublicationLeavesNothingOfTheOldUnit() throws InterruptedException {
        var vm = Engine.create().newVm(_ -> {});
        vm.load(Source.of("m.script", "export global fn twice(n: i32) -> i32 { return n * 2; }"));
        var twice = vm.snippet("twice(2)", IntSupplier.class);
        assertThat(twice.getAsInt()).isEqualTo(4);
        var level = vm.defineVariable("gold", ScriptType.I32, 1);
        var old = new WeakReference<ClassLoader>(loaderOf(vm, "m"));

        vm.reload(List.of(Source.of("m.script", "export global fn twice(n: f32) -> i32 { return 1; }")));

        assertThat(collectUntil(() -> old.get() == null))
                .as("the replaced version's class loader should be collected")
                .isTrue();
        assertThat(level.get()).isEqualTo(1);
        VmInvariants.checkAfterReload(vm);
    }

    /// A watch of a function-valued variable, pending when the reload runs since a listener before it threw,
    /// compares and stores the variable's value again (milestone 9 design 3.3): its capture keeps nothing of the
    /// replaced version.
    @Test
    void aPendingWatchKeepsNothingOfTheReplacedVersion() throws InterruptedException {
        var vm = Engine.create().newVm(_ -> {});
        var source = """
                var n = 0;
                var f: fn() -> i32 = fn() => 1;
                export fn bump() {
                    n += 1;
                    f = fn() => n;
                }
                """;
        vm.load(Source.of("m.script", source));
        var failures = new int[] {1};
        vm.watch("m", "n", () -> {
            if (failures[0]-- > 0) {
                throw new IllegalStateException("listener");
            }
        });
        var heard = new ArrayList<String>();
        vm.watch("m", "f", () -> heard.add("f"));
        assertThatThrownBy(() -> vm.call("m", "bump")).hasMessage("listener");
        assertThat(heard).isEmpty();
        var old = new WeakReference<ClassLoader>(loaderOf(vm, "m"));

        vm.reload(List.of(Source.of("m.script", source)));

        assertThat(heard).containsExactly("f");
        assertThat(collectUntil(() -> old.get() == null))
                .as("the replaced version's class loader should be collected")
                .isTrue();
        VmInvariants.checkAfterReload(vm);
    }

    private static ClassLoader loaderOf(Vm vm, String moduleName) {
        return Objects.requireNonNull(ApiAccess.factory().runtimeOf(vm).module(moduleName), moduleName)
                .loader();
    }
}
