package be.imgn.script.docs.examples.limits;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.Engine;
import be.imgn.script.ResourceLimits;
import be.imgn.script.ScriptTrap;
import be.imgn.script.Source;
import be.imgn.script.TrapKind;
import be.imgn.script.Vm;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class LimitsExamplesTest {

    private final List<String> printed = new ArrayList<>();
    private final Vm vm = ModHost.engine().newVm(printed::add);
    private final ModHost host = new ModHost(vm);

    @Test
    void theGreedyModIsDisabledAndTheFairOneGoesOn() {
        host.install(Source.of("greedy.script", "on turn.ended(turn) { var n = 0; while n >= 0 { n += 1; } }"));
        host.install(Source.of("fair.script", "on turn.ended(turn) { print(\"Turn ${turn} ends\"); }"));

        host.endTurn(1);
        host.endTurn(2);

        assertThat(host.log())
                .containsExactly("greedy: execution budget exceeded (limit 200000 steps)", "greedy disabled");
        assertThat(printed).containsExactly("Turn 1 ends", "Turn 2 ends");
    }

    @Test
    void aModInstallsUnderATighterBudget() {
        var mod = Source.of("slow.script", "var n = 0; while n < 100000 { n += 1; }");

        assertThatThrownBy(() -> host.install(mod)).isInstanceOfSatisfying(ScriptTrap.class, trap -> {
            assertThat(trap.kind()).isEqualTo(TrapKind.EXECUTION_BUDGET_EXCEEDED);
            assertThat(trap.limit()).hasValue(50_000);
        });
        assertThat(vm.limits().executionBudget()).isEqualTo(200_000);
        vm.load(mod);
        assertThat(vm.evaluateInModule("slow", "n")).isEqualTo(100_000);
    }

    @Test
    void theVmSizeTrapsBeforeTheWriteAndTheVmStaysUsable() {
        vm.load(Source.of("hoard.script", """
                var chests: List<List<string>> = [];
                export fn grow() {
                    var chest: List<string> = [];
                    for i in 0..1000 {
                        chest.add("a long name for the coin number ${i} of the dragon's hoard");
                    }
                    chests.add(chest);
                }
                export fn count() -> i32 { return chests.length; }
                """));

        var calls = 0;
        try {
            while (calls < 1_000) {
                vm.call("hoard", "grow");
                calls++;
            }
        } catch (ScriptTrap trap) {
            assertThat(trap.kind()).isEqualTo(TrapKind.VM_SIZE_EXCEEDED);
        }

        assertThat(calls).isLessThan(1_000);
        assertThat(vm.size()).isLessThanOrEqualTo(4 << 20);
        assertThat((Integer) vm.call("hoard", "count")).isEqualTo(calls);
    }

    @Test
    void anEngineWithoutMeteringAcceptsNoLimit() {
        assertThatThrownBy(() -> Engine.builder().limits(ResourceLimits.DEFAULT).build())
                .isInstanceOf(IllegalStateException.class);
    }
}
