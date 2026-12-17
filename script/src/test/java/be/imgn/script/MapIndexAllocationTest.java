package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import be.imgn.script.internal.runtime.VmInvariants;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/// A metered map's index is rebuilt when its length crosses a power of two (milestone 8 design EB5), and the
/// operation that crosses it charges the new index to the allocation budget before anything changes: an addition
/// or a removal whose budget cannot pay for the index traps and leaves the map as it was.
@Timeout(value = 30, unit = TimeUnit.SECONDS)
class MapIndexAllocationTest {

    /// A map of 1,024 entries, at a power of two, and the functions that cross it each way.
    private static final String SCRIPT = """
            var m: Map<i32, i32> = [:];

            export fn fill(count: i32) {
                var key = 0;
                while key < count {
                    m[key] = key;
                    key += 1;
                }
            }

            export fn add(key: i32) { m[key] = key; }

            export fn drop(key: i32) { m.remove(key); }

            export fn length() -> i32 { return m.length; }

            export fn holds(key: i32) -> bool { return m.contains(key); }
            """;

    /// A budget the rows of one addition or removal fit in, but not an index of 1,024 slots or more.
    private static final long BUDGET = 2_048;

    private final List<String> printed = new ArrayList<>();

    /// The addition that makes 1,025 entries rebuilds the index at 4,096 slots: its budget traps before the entry
    /// is published, and the map keeps its 1,024 entries; without the limit the addition succeeds.
    @Test
    void anAdditionThatCannotPayForTheNewIndexChangesNothing() {
        var vm = filledVm(1_024);
        vm.setLimits(ResourceLimits.NONE.withAllocationBudget(BUDGET));

        var trap = catchThrowableOfType(ScriptTrap.class, () -> vm.call("m", "add", 1_024));

        assertThat(trap).isNotNull();
        assertThat(trap.kind()).isEqualTo(TrapKind.ALLOCATION_BUDGET_EXCEEDED);
        assertThat(vm.call("m", "length")).isEqualTo(1_024);
        assertThat(vm.call("m", "holds", 1_024)).isEqualTo(false);
        VmInvariants.check(vm);
        vm.setLimits(ResourceLimits.NONE);
        vm.call("m", "add", 1_024);
        assertThat(vm.call("m", "length")).isEqualTo(1_025);
        VmInvariants.check(vm);
    }

    /// The removal that leaves 1,024 entries of 1,025 rebuilds the index at 2,048 slots: its budget traps before
    /// the entry is removed, and the map keeps its 1,025 entries; without the limit the removal succeeds.
    @Test
    void aRemovalThatCannotPayForTheNewIndexChangesNothing() {
        var vm = filledVm(1_025);
        vm.setLimits(ResourceLimits.NONE.withAllocationBudget(BUDGET));

        var trap = catchThrowableOfType(ScriptTrap.class, () -> vm.call("m", "drop", 1_024));

        assertThat(trap).isNotNull();
        assertThat(trap.kind()).isEqualTo(TrapKind.ALLOCATION_BUDGET_EXCEEDED);
        assertThat(vm.call("m", "length")).isEqualTo(1_025);
        assertThat(vm.call("m", "holds", 1_024)).isEqualTo(true);
        VmInvariants.check(vm);
        vm.setLimits(ResourceLimits.NONE);
        vm.call("m", "drop", 1_024);
        assertThat(vm.call("m", "length")).isEqualTo(1_024);
        VmInvariants.check(vm);
    }

    /// Returns a metered VM whose map holds the keys `0` to `count - 1`, filled without limits.
    private Vm filledVm(int count) {
        var vm = Metering.METERED.builder().build().newVm(printed::add);
        vm.setLimits(ResourceLimits.NONE);
        vm.load(Source.of("m.script", SCRIPT));
        vm.call("m", "fill", count);
        return vm;
    }
}
