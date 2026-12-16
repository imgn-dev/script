package be.imgn.script.internal.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Engine;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.internal.ApiAccess;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/// Timing is an engine setting chosen when a VM's handles and registries are built (milestone 9 design D4, 4.3): a VM
/// of an untimed engine has no timer, so its host entries get no timing layer and its dispatches keep no record, as
/// `MeteringSwitchTest` checks for metering; a timed VM's dispatches all keep one, which the timer's
/// switch needs.
class TimingSwitchTest {

    private static final String MODULE = "on probe.hit(n) { host.depth(); }";

    @Test
    void anUntimedUnmeteredVmHasNoTimerAndItsDispatchesKeepNoRecord() {
        var depths = new ArrayList<Integer>();
        var runtime = runtimeRaising(Engine.builder(), depths);

        assertThat(runtime.entryState().timer()).isNull();
        assertThat(runtime.entryState().dispatches().timer()).isNull();
        assertThat(depths).isEqualTo(List.of(0, 0));
    }

    @Test
    void aTimedVmHasATimerAndEachOfItsDispatchesKeepsARecord() {
        var depths = new ArrayList<Integer>();
        var runtime = runtimeRaising(Engine.builder().timing(true), depths);

        assertThat(runtime.entryState().timer()).isNotNull();
        assertThat(depths).isEqualTo(List.of(1, 1));
    }

    /// Returns the runtime of a VM of the engine `builder` builds, after raising its event `probe.hit` from the host
    /// and from a script, each handler adding the depth of the VM's dispatch stack to `depths`.
    private static VmRuntime runtimeRaising(Engine.Builder builder, List<Integer> depths) {
        var vm = builder.declareEvent("probe.hit", ScriptType.I32).build().newVm(_ -> {});
        var runtime = ApiAccess.factory().runtimeOf(vm);
        vm.defineFunction(
                "host.depth",
                Runnable.class,
                () -> depths.add(runtime.entryState().dispatches().depth()));
        vm.load(Source.of("handler.script", MODULE));
        vm.load(Source.of("raiser.script", "export fn fire() { events.probe.hit.raise(1); }"));
        vm.raise("probe.hit", 1);
        vm.call("raiser", "fire");
        return runtime;
    }
}
