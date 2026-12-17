package be.imgn.script.docs.examples.performance;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Engine;
import org.junit.jupiter.api.Test;

class PerformanceExamplesTest {

    @Test
    void theHandleRunsEachFrame() {
        var vm = Engine.create().newVm(line -> {});
        var swarm = new Swarm(vm);

        for (var frame = 0; frame < 10; frame++) {
            swarm.frame(0.5f);
        }

        assertThat(vm.call("swarm", "farthest")).isEqualTo(500.0f);
        assertThat(vm.size()).isPositive();
    }

    @Test
    void aPreparedFrameAllocatesNothing() {
        var vm = Engine.create().newVm(line -> {});
        var swarm = new Swarm(vm);

        assertThat(FrameAllocation.bytesPerThousandFrames(swarm)).isZero();
    }
}
