package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.internal.save.AllocationMeter;
import java.util.concurrent.TimeUnit;
import java.util.function.IntUnaryOperator;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// A light trap's cost on the host's thread does not grow with the depth of the Java stack (design 5.6): a call
/// that traps, an integer division by zero or a runaway loop that a budget of 10,000 stops, allocates about the
/// same bytes 100 Java frames deeper, and about two kilobytes, where a Java stack trace and a walk of the whole
/// stack once cost a hundred kilobytes and more. Each trap is warmed up first, so that its code is compiled, and
/// the least bytes of a few measured rounds are kept, against compilation's noise.
@Timeout(value = 60, unit = TimeUnit.SECONDS)
class TrapCostTest {

    /// The most bytes a light trap allocates, about twice what it does on Java 25.
    private static final long MOST_BYTES = 4096;

    /// The most bytes a light trap allocates more 100 Java frames deeper; a Java stack trace alone takes about
    /// 2,000 more.
    private static final long MOST_DEEPER_BYTES = 256;

    private static final int WARM_UP_TRAPS = 5000;
    private static final int ROUNDS = 5;
    private static final int TRAPS_PER_ROUND = 200;

    @ParameterizedTest
    @ValueSource(strings = {"divide", "spin"})
    void aLightTrapsAllocationDoesNotGrowWithTheStack(String function) {
        var vm = Engine.builder()
                .lightTraps(true)
                .metering(true)
                .limits(ResourceLimits.DEFAULT.withExecutionBudget(10_000))
                .build()
                .newVm(_ -> {});
        vm.load(Source.of("game.script", """
                export fn divide(n: i32) -> i32 { return 100 / n; }
                export fn spin(n: i32) -> i32 { var i = 0; while true { i += n; } return i; }
                """));
        var call = vm.function("game", function, IntUnaryOperator.class);

        var shallow = bytesPerTrap(80, call);
        var deep = bytesPerTrap(180, call);

        assertThat(shallow).as("bytes of a trap 80 frames deeper").isLessThanOrEqualTo(MOST_BYTES);
        assertThat(deep - shallow).as("bytes more 100 frames deeper").isLessThanOrEqualTo(MOST_DEEPER_BYTES);
    }

    /// Returns the least bytes that one trap of `call`, called `depth` Java frames deeper, allocates on the thread.
    private static long bytesPerTrap(int depth, IntUnaryOperator call) {
        for (var trap = 0; trap < WARM_UP_TRAPS; trap++) {
            trapAt(depth, call);
        }
        var least = Long.MAX_VALUE;
        for (var round = 0; round < ROUNDS; round++) {
            var before = AllocationMeter.allocatedBytes();
            for (var trap = 0; trap < TRAPS_PER_ROUND; trap++) {
                trapAt(depth, call);
            }
            least = Math.min(least, (AllocationMeter.allocatedBytes() - before) / TRAPS_PER_ROUND);
        }
        return least;
    }

    private static void trapAt(int depth, IntUnaryOperator call) {
        if (depth > 0) {
            trapAt(depth - 1, call);
            return;
        }
        try {
            var _ = call.applyAsInt(0);
        } catch (ScriptTrap expected) {
            // The trap whose cost is measured.
        }
    }
}
