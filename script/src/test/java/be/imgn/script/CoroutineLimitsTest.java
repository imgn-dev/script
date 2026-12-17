package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.runtime.VmInvariants;
import be.imgn.script.internal.runtime.support.Scheduler;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/// The limits of coroutines in a metered VM (milestone 10 design 7.1, 7.2): a tick grants each starting module a
/// share of the budget, so that a module that starts another's coroutines spends its own share; the depth a resume
/// adds is given back at its suspension and its trap; frames count in the VM size while they live; and `start`
/// charges the allocation budget before anything changes.
@Timeout(value = 30, unit = TimeUnit.SECONDS)
class CoroutineLimitsTest {

    /// The seconds of a tick of a 60 Hz game.
    private static final float FRAME = 1f / 60;

    /// The budget of the share tests: `spin(400)` fits a share twice, not three times (its loop is charged in
    /// chunks of 1 to 256 iterations, 511 in all).
    private static final long BUDGET = 1200;

    private static final String LIBRARY = """
            export fn spin(n: i32) -> i32 {
                var i = 0;
                while i < n {
                    i += 1;
                }
                return i;
            }
            export coroutine fn work(label: string) {
                while true {
                    wait next;
                    spin(400);
                    print(label);
                }
            }
            """;

    private final List<String> printed = new ArrayList<>();

    /// B's coroutines of the library spend B's share, which a third one exhausts, blocking B for the rest of the
    /// tick; A's coroutines of the same function, before and after B's in start order, run on A's share, untouched.
    /// The next tick grants fresh shares.
    @Test
    void eachStartingModuleSpendsItsOwnShareInATick() {
        var vm = meteredVm(ResourceLimits.NONE.withExecutionBudget(BUDGET));
        vm.load(Source.of("library.script", LIBRARY));
        vm.load(Source.of("a.script", """
                import library;
                start library.work("a1");
                export fn more() { start library.work("a2"); }
                """));
        vm.load(Source.of("b.script", """
                import library;
                export fn begin() {
                    start library.work("b1");
                    start library.work("b2");
                    start library.work("b3");
                }
                """));
        vm.call("b", "begin");
        vm.call("a", "more");

        var trap = catchThrowableOfType(ScriptTrap.class, () -> vm.advance(FRAME));

        assertThat(trap.kind()).isEqualTo(TrapKind.EXECUTION_BUDGET_EXCEEDED);
        assertThat(trap.budgetOwner()).contains("b");
        assertThat(printed).containsExactly("a1", "b1", "b2", "a2");
        VmInvariants.check(vm);
        printed.clear();
        vm.advance(FRAME);
        assertThat(printed).containsExactly("a1", "b1", "b2", "a2");
        VmInvariants.check(vm);
    }

    /// A coroutine whose every resume fits the budget runs for as many ticks as it likes: each tick is a call of
    /// its own.
    @Test
    void eachTickGrantsAFreshShare() {
        var vm = meteredVm(ResourceLimits.NONE.withExecutionBudget(BUDGET));
        vm.load(Source.of("library.script", LIBRARY));
        vm.load(Source.of("a.script", "import library;\nstart library.work(\"a\");"));

        for (var tick = 0; tick < 10; tick++) {
            vm.advance(FRAME);
        }

        assertThat(printed).hasSize(10);
        VmInvariants.check(vm);
    }

    /// The depth a resume adds is given back when it suspends and when it traps: two coroutines that each recurse
    /// as deep as a tick allows both run in one tick, and one that recurses deeper traps without taking depth from
    /// the next.
    @Test
    void theDepthOfAResumeIsGivenBackAtItsSuspensionAndItsTrap() {
        var vm = meteredVm(ResourceLimits.NONE.withCallDepth(64));
        vm.load(Source.of("m.script", """
                fn deep(n: i32) -> i32 {
                    if n == 0 {
                        return 0;
                    }
                    return deep(n - 1) + 1;
                }
                coroutine fn diver(n: i32) {
                    wait next;
                    print(deep(n));
                    wait next;
                }
                export fn dive(n: i32) { start diver(n); }
                """));
        var deepest = deepestInATick(vm);
        printed.clear();

        vm.call("m", "dive", deepest);
        vm.call("m", "dive", deepest);
        vm.advance(FRAME);
        assertThat(printed).containsExactly(String.valueOf(deepest), String.valueOf(deepest));
        vm.call("m", "dive", deepest + 1);
        vm.call("m", "dive", deepest);
        var trap = catchThrowableOfType(ScriptTrap.class, () -> vm.advance(FRAME));

        assertThat(trap.kind()).isEqualTo(TrapKind.CALL_DEPTH_EXCEEDED);
        assertThat(printed).containsExactly(String.valueOf(deepest), String.valueOf(deepest), String.valueOf(deepest));
        VmInvariants.check(vm);
    }

    /// Returns the deepest recursion of `deep` that a coroutine of `vm` resumed by a tick reaches without trapping.
    private int deepestInATick(Vm vm) {
        var depth = 1;
        while (true) {
            vm.call("m", "dive", depth);
            try {
                vm.advance(FRAME);
            } catch (ScriptTrap trap) {
                assertThat(trap.kind()).isEqualTo(TrapKind.CALL_DEPTH_EXCEEDED);
                return depth - 1;
            }
            depth++;
        }
    }

    /// Frames count in the VM size while their coroutines live: 96 bytes, and 4 per `i32` slot or result scalar,
    /// given back when the coroutine finishes or is cancelled; an owned child's frame, until its waiter took its
    /// result.
    @Test
    void theVmSizeGrowsWithEachLiveFrameAndShrinksAtItsEnd() {
        var vm = meteredVm(ResourceLimits.NONE);
        vm.load(Source.of("m.script", """
                coroutine fn counting(n: i32) { wait next; }
                coroutine fn forever(n: i32) { wait 1000.0; }
                coroutine fn answer(n: i32) -> i32 {
                    wait next;
                    return n;
                }
                coroutine fn asking() {
                    let n = wait answer(1);
                    wait 1000.0;
                }
                export fn begin() {
                    start counting(1);
                    start forever(2);
                }
                export fn ask() { start asking(); }
                """));
        var empty = vm.size();

        vm.call("m", "begin");
        assertThat(vm.size()).isEqualTo(empty + 200);
        vm.advance(FRAME);
        assertThat(vm.size()).isEqualTo(empty + 100);
        vm.call("m", "ask");
        assertThat(vm.size()).isEqualTo(empty + 100 + 104 + 100);
        VmInvariants.check(vm);
        vm.advance(FRAME);
        assertThat(vm.size()).isEqualTo(empty + 100 + 100);
        VmInvariants.check(vm);
        vm.cancelCoroutines("m");

        assertThat(vm.size()).isEqualTo(empty);
        assertThat(scheduler(vm).liveCount()).isZero();
        VmInvariants.check(vm);
    }

    /// `start` charges the frame to the allocation budget before anything changes: a frame larger than the budget
    /// traps, and no coroutine lives, counts or adds to the VM size.
    @Test
    void startChargesTheAllocationBudgetBeforeAnythingChanges() {
        var vm = meteredVm(ResourceLimits.NONE.withAllocationBudget(64).withMaxCoroutines(1));
        vm.load(Source.of("m.script", """
                coroutine fn idle() { wait next; }
                export fn begin() { start idle(); }
                """));
        var size = vm.size();

        var trap = catchThrowableOfType(ScriptTrap.class, () -> vm.call("m", "begin"));

        assertThat(trap.kind()).isEqualTo(TrapKind.ALLOCATION_BUDGET_EXCEEDED);
        assertThat(scheduler(vm).liveCount()).isZero();
        assertThat(vm.size()).isEqualTo(size);
        VmInvariants.check(vm);
        vm.setLimits(ResourceLimits.NONE.withMaxCoroutines(1));
        vm.call("m", "begin");
        assertThat(scheduler(vm).liveCount()).isEqualTo(1);
        VmInvariants.check(vm);
    }

    private Vm meteredVm(ResourceLimits limits) {
        var vm = Metering.METERED.builder().build().newVm(printed::add);
        vm.setLimits(limits);
        return vm;
    }

    private static Scheduler scheduler(Vm vm) {
        return ApiAccess.factory().runtimeOf(vm).scheduler();
    }
}
