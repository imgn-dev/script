package be.imgn.script.internal.runtime;

import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Engine;
import be.imgn.script.Source;
import be.imgn.script.Vm;
import be.imgn.script.internal.ApiAccess;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/// What a watch's capture keeps (milestone 9 design 3.3): room for the value of its last comparison, not for the
/// largest value it ever compared, so that an unchanged comparison costs what the value holds now.
class WatchCaptureTest {

    /// The room a capture keeps for a value of two storages and two scalars: a few positions and a small table.
    private static final int SMALL_CAPACITY = 64;

    private final List<String> heard = new ArrayList<>();

    @Test
    @Timeout(60)
    void aCaptureShrinksOnceItsValueDoes() {
        var vm = Engine.create().newVm(_ -> {});
        vm.load(Source.of("m.script", """
                var big: List<List<i32>> = [];
                export fn fill(n: i32) { var i = 0; while i < n { big.add([i]); i += 1; } }
                export fn shrink() { big = [[1]]; }
                export fn touch() {}
                """));
        vm.watch("m", "big", () -> heard.add("big"));

        vm.call("m", "fill", 100_000);
        var large = captureCapacity(vm);
        vm.call("m", "shrink");
        var small = captureCapacity(vm);
        vm.call("m", "touch");

        assertThat(large).isGreaterThan(200_000);
        assertThat(small).isLessThanOrEqualTo(SMALL_CAPACITY);
        assertThat(captureCapacity(vm)).isEqualTo(small);
        assertThat(heard).containsExactly("big", "big");
    }

    /// A capture that keeps the same value keeps its room: an unchanged comparison allocates nothing.
    @Test
    @Timeout(60)
    void aCaptureKeepsItsRoomWhileItsValueKeepsItsSize() {
        var vm = Engine.create().newVm(_ -> {});
        vm.load(Source.of("m.script", """
                var big: List<List<i32>> = [];
                export fn fill(n: i32) { var i = 0; while i < n { big.add([i]); i += 1; } }
                export fn touch() {}
                """));
        vm.watch("m", "big", () -> heard.add("big"));
        vm.call("m", "fill", 1_000);
        var capacity = captureCapacity(vm);

        vm.call("m", "touch");
        vm.call("m", "touch");

        assertThat(captureCapacity(vm)).isEqualTo(capacity);
        assertThat(heard).containsExactly("big");
    }

    private static int captureCapacity(Vm vm) {
        var watches =
                requireNonNull(ApiAccess.factory().runtimeOf(vm).entryState().watches(), "watches");
        return watches.captureCapacities().getFirst();
    }
}
