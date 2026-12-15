package be.imgn.script.internal.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Engine;
import be.imgn.script.ResourceLimits;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.Vm;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.save.AllocationMeter;
import java.util.Objects;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// What a metered call really allocates is bounded by what it was charged (milestone 8 design AL3, AL5): over
/// adversarial shapes of script code, the bytes the thread allocates during a warmed call are at most the bytes
/// charged against the allocation budget, plus [#CALL_ALLOWANCE] for the call's own entry (AL4). Each shape keeps
/// its data in locals, so no capacity is alive when the call starts, and runs twice in its VM before it is
/// measured, so that linkage and the arena's and pin stack's high-water marks are not counted. An allocation point
/// that forgets to charge fails its shape: each allocates far more than the allowance.
class AllocationBoundTest {

    /// The allowance of one host call, fixed before any run (AL4): the arguments' array and boxes, the result
    /// and the entry's bookkeeping.
    private static final long CALL_ALLOWANCE = 4096;

    /// How many times the shape runs in a VM of its own before it is measured, so that its code is compiled.
    private static final int WARM_UP_CALLS = 30;

    /// How many measured calls each shape makes; the least they allocate is kept, against compilation's noise.
    private static final int MEASURED_CALLS = 3;

    /// The elements, strings or values each shape makes.
    private static final int COUNT = 400;

    private static final Engine ENGINE = Engine.builder()
            .metering(true)
            .limits(ResourceLimits.DEFAULT)
            .declareEvent("tick", ScriptType.F32)
            .build();

    private static final String MODULE = """
            fn listGrowth(n: i32) {
                var xs: List<i32> = [];
                for i in 0..n { xs.add(i); }
                var names: List<string> = [];
                for i in 0..n { names.insert(0, "x"); }
                while names.length > 0 { names.removeLast(); }
            }
            fn clearAndRefill(n: i32) {
                var xs: List<i32> = [];
                for round in 0..8 {
                    xs.clear();
                    for i in 0..n { xs.add(i + round); }
                }
            }
            fn copiesOfAClearedList(n: i32) {
                var big: List<i32> = [];
                for i in 0..n { big.add(i); }
                big.clear();
                big.add(1);
                var copies: List<List<i32>> = [];
                for i in 0..n {
                    var copy = big;
                    copy.add(i);
                    copies.add(copy);
                }
            }
            fn mapGrowth(n: i32) {
                var m: Map<i32, string> = [:];
                for i in 0..n { m[i] = "v"; }
                for i in 0..n { if i % 3 != 0 { m.remove(i); } }
                for i in 0..n { m[i + n] = "w"; }
            }
            fn strings(n: i32) {
                var s = "";
                for i in 0..n { s = s + "ab"; }
                var parts: List<string> = [];
                for i in 0..n {
                    parts.add(s.substring(i, i + n / 2));
                    parts.add("${i}:${s.length}");
                    parts.add(" ${i} ".trim());
                }
            }
            fn smallCollections(n: i32) {
                var lists: List<List<i32>> = [];
                var maps: List<Map<i32, i32>> = [];
                for i in 0..n {
                    lists.add([i]);
                    maps.add([i: i]);
                }
            }
            fn lambdas(n: i32) {
                let weights = [1, 2, 3];
                var made: List<fn() -> i32> = [];
                for i in 0..n {
                    let k = i;
                    made.add(fn() => k + weights.length);
                }
            }
            fn subscriptions(n: i32) {
                var kept: List<Subscription> = [];
                for i in 0..n {
                    let k = i;
                    kept.add(events.tick.subscribe(fn(dt) => print("${k}")));
                }
                for subscription in kept { subscription.cancel(); }
            }
            export fn run(shape: i32, n: i32) {
                match shape {
                    0 => listGrowth(n),
                    1 => clearAndRefill(n),
                    2 => copiesOfAClearedList(n),
                    3 => mapGrowth(n),
                    4 => strings(n),
                    5 => lambdas(n),
                    6 => smallCollections(n),
                    _ => subscriptions(n),
                }
            }
            """;

    /// Each shape allocates at most what it was charged, plus the call's allowance.
    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2, 3, 4, 5, 6, 7})
    void allocatesAtMostWhatItWasCharged(int shape) {
        var warmUp = newVm();
        for (var call = 0; call < WARM_UP_CALLS; call++) {
            warmUp.call("m", "run", shape, COUNT);
        }
        var vm = newVm();
        var meter = Objects.requireNonNull(ApiAccess.factory().runtimeOf(vm).meter());
        vm.call("m", "run", shape, COUNT);
        vm.call("m", "run", shape, COUNT);
        var allocated = Long.MAX_VALUE;
        var charged = 0L;
        for (var call = 0; call < MEASURED_CALLS; call++) {
            var before = AllocationMeter.allocatedBytes();
            vm.call("m", "run", shape, COUNT);
            allocated = Math.min(allocated, AllocationMeter.allocatedBytes() - before);
            charged = ResourceLimits.UNLIMITED - meter.bytesLeft();
        }
        assertThat(charged).as("charged").isGreaterThan(CALL_ALLOWANCE);
        assertThat(allocated)
                .as("bytes allocated by shape %d, charged %d", shape, charged)
                .isLessThanOrEqualTo(charged + CALL_ALLOWANCE);
    }

    private static Vm newVm() {
        var vm = ENGINE.newVm(_ -> {});
        vm.load(Source.of("m.script", MODULE));
        return vm;
    }
}
