package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.function.IntConsumer;
import java.util.function.IntUnaryOperator;
import org.junit.jupiter.api.Test;

/// [Vm#allocatedBytes()]: the bytes charged to the allocation budget since the VM was created, a counter the host
/// samples around a call, exact and the same for the same calls on the same state; and a budget of 0, under which
/// the calls that charge nothing run and the first charge traps.
class AllocatedBytesTest {

    private static final String MODULE = """
            struct Unit { hp: i32, alive: bool }
            var units = [Unit { hp: 3, alive: true }, Unit { hp: 1, alive: true }];
            var names: List<string> = [];
            var hits = 0;
            export fn step(n: i32) -> i32 {
                units[n % 2].hp -= 1;
                var sum = 0;
                for unit in units { sum += unit.hp; }
                return sum;
            }
            export fn grow(n: i32) -> i32 {
                names.add("unit ${n}");
                return names.length;
            }
            export fn fail(n: i32) -> i32 {
                let text = "#${n}";
                return 1 / (n - n) + text.length;
            }
            on hit(n) { hits += n; }
            on hit(n) { names.add("hit ${n}"); }
            """;

    @Test
    void anUnmeteredVmChargesNothingToRead() {
        var vm = Engine.create().newVm(_ -> {});

        assertThatThrownBy(vm::allocatedBytes)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("not metered");
    }

    @Test
    void aCallThatAllocatesNoScriptDataChargesNothing() {
        var vm = meteredVm();
        var step = vm.function("game", "step", IntUnaryOperator.class);

        var before = vm.allocatedBytes();
        for (var call = 0; call < 100; call++) {
            var _ = step.applyAsInt(call);
        }

        assertThat(vm.allocatedBytes()).isEqualTo(before);
    }

    @Test
    void theCounterGrowsByWhatEachCallCharges() {
        var first = meteredVm();
        var second = meteredVm();
        var grow = first.function("game", "grow", IntUnaryOperator.class);

        var start = first.allocatedBytes();
        var _ = grow.applyAsInt(7);
        var once = first.allocatedBytes() - start;
        var _ = grow.applyAsInt(8);
        var twice = first.allocatedBytes() - start;
        var again = second.allocatedBytes();
        second.call("game", "grow", 7);

        assertThat(once).isPositive();
        assertThat(twice).isGreaterThan(once);
        assertThat(second.allocatedBytes() - again).isEqualTo(once);
    }

    /// A call that traps after it allocated keeps its charges: the counter counts what was charged, not what
    /// survived.
    @Test
    void aTrappedCallKeepsItsCharges() {
        var vm = meteredVm();

        var before = vm.allocatedBytes();
        assertThatThrownBy(() -> vm.call("game", "fail", 3)).isInstanceOf(ScriptTrap.class);

        assertThat(vm.allocatedBytes()).isGreaterThan(before);
    }

    /// A raise grants each module a share of its own; the counter adds every share's charges, the same in two VMs
    /// of the same state.
    @Test
    void aRaiseAddsTheChargesOfEveryHandler() {
        var vm = meteredVm();
        var other = meteredVm();
        var hit = vm.event("hit", IntConsumer.class);

        var before = vm.allocatedBytes();
        hit.accept(7);
        var raised = vm.allocatedBytes() - before;
        var otherBefore = other.allocatedBytes();
        other.raise("hit", 7);

        assertThat(raised).isPositive().isEqualTo(other.allocatedBytes() - otherBefore);
    }

    /// In a timed metered engine, the modules' timings split the same charges.
    @Test
    void theModulesTimingsSplitTheCounter() {
        var vm = Engine.builder()
                .metering(true)
                .timing(true)
                .declareEvent("hit", ScriptType.I32)
                .build()
                .newVm(_ -> {});
        vm.load(Source.of("game.script", MODULE));
        vm.resetTimings();

        var before = vm.allocatedBytes();
        vm.call("game", "grow", 1);
        vm.raise("hit", 2);
        var modules =
                vm.moduleTimings().stream().mapToLong(Timing::allocatedBytes).sum();

        assertThat(modules).isEqualTo(vm.allocatedBytes() - before).isPositive();
    }

    /// Under a budget of 0, a call that charges nothing runs, and the first charge traps.
    @Test
    void aZeroBudgetTrapsTheFirstCharge() {
        var vm = meteredVm();
        var step = vm.function("game", "step", IntUnaryOperator.class);
        var grow = vm.function("game", "grow", IntUnaryOperator.class);
        vm.setLimits(vm.limits().withAllocationBudget(0));

        assertThat(step.applyAsInt(1)).isEqualTo(3);
        assertThatThrownBy(() -> grow.applyAsInt(1))
                .isInstanceOfSatisfying(
                        ScriptTrap.class,
                        trap -> assertThat(trap.kind()).isEqualTo(TrapKind.ALLOCATION_BUDGET_EXCEEDED))
                .hasMessageContaining("limit 0 bytes");
    }

    private static Vm meteredVm() {
        var vm = Engine.builder()
                .metering(true)
                .declareEvent("hit", ScriptType.I32)
                .build()
                .newVm(_ -> {});
        vm.load(Source.of("game.script", MODULE));
        return vm;
    }
}
