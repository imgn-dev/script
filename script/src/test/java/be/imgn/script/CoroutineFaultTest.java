package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.runtime.VmInvariants;
import be.imgn.script.internal.runtime.support.CoroutineHandle;
import be.imgn.script.internal.runtime.support.RuntimeHooks;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// Faults of coroutines (milestone 10 design 3.3, 7.1, 7.3): JVM errors leaving a resume, a start or a tick, traps
/// in a tick handled as a dispatch's handlers' traps, disabled modules, failed installations and
/// [Vm#cancelCoroutines(String)].
@Timeout(value = 60, unit = TimeUnit.SECONDS)
class CoroutineFaultTest {

    /// The seconds of a tick of a 60 Hz game.
    private static final float FRAME = 1f / 60;

    private final List<String> printed = new ArrayList<>();

    /// An `Error` leaving a resume ends its coroutine as trapped and leaves the tick; the next tick resumes the
    /// others as usual.
    @Test
    void anErrorLeavingAResumeEndsItsCoroutine() {
        var vm = newVm(Engine.builder().build());
        vm.load(Source.of("m.script", """
                coroutine fn allocating() {
                    wait next;
                    let items = [1, 2];
                    print(items.length);
                }
                coroutine fn steady() {
                    wait next;
                    print("steady");
                }
                start allocating();
                start steady();
                """));

        withErrorAt(
                RuntimeHooks.ALLOCATION,
                () -> assertThatThrownBy(() -> vm.advance(FRAME)).isInstanceOf(InjectedError.class));
        assertThat(liveCoroutines(vm)).isEqualTo(1);
        vm.advance(FRAME);

        assertThat(printed).containsExactly("steady");
        assertThat(liveCoroutines(vm)).isZero();
        VmInvariants.check(vm);
    }

    /// An `Error` leaving the first run of a coroutine ends it as trapped and leaves the `start`.
    @Test
    void anErrorLeavingAStartEndsItsCoroutine() {
        var vm = newVm(Engine.builder().build());
        vm.load(Source.of("m.script", """
                coroutine fn allocating() {
                    let items = [1, 2];
                    wait next;
                    print(items.length);
                }
                export fn begin() { start allocating(); }
                """));

        withErrorAt(
                RuntimeHooks.ALLOCATION,
                () -> assertThatThrownBy(() -> vm.call("m", "begin")).isInstanceOf(InjectedError.class));

        assertThat(liveCoroutines(vm)).isZero();
        VmInvariants.check(vm);
        vm.call("m", "begin");
        vm.advance(FRAME);
        assertThat(printed).containsExactly("2");
        VmInvariants.check(vm);
    }

    /// An `Error` leaving a waiter that an end resumes in a tick ends the waiter as trapped, which cancels its own
    /// waiters, and leaves the tick, whose state is restored: the next tick runs as usual.
    @Test
    void anErrorLeavingAResumedWaiterLeavesTheTickRestored() {
        var vm = newVm(Engine.builder().build());
        vm.load(Source.of("m.script", """
                coroutine fn awaited() { wait next; }
                coroutine fn allocating(c: Coroutine) {
                    wait c;
                    let items = [1, 2];
                    print(items.length);
                }
                coroutine fn last(c: Coroutine) {
                    wait c;
                    print("never");
                }
                coroutine fn steady() {
                    wait next;
                    print("steady");
                }
                let allocator = start allocating(start awaited());
                start last(allocator);
                start steady();
                """));

        withErrorAt(
                RuntimeHooks.ALLOCATION,
                () -> assertThatThrownBy(() -> vm.advance(FRAME)).isInstanceOf(InjectedError.class));
        assertThat(liveCoroutines(vm)).isEqualTo(1);
        vm.advance(FRAME);

        assertThat(printed).containsExactly("steady");
        assertThat(liveCoroutines(vm)).isZero();
        VmInvariants.check(vm);
    }

    /// A trap in a tick counts once as a fault of the module whose code trapped; the tick goes on with the other
    /// coroutines and throws its first trap at its end, the later ones suppressed.
    @Test
    void trapsInATickAreCountedAndTheFirstIsThrownWithTheOthersSuppressed() {
        var vm = newVm(Engine.builder().build());
        vm.load(Source.of("lib.script", """
                export coroutine fn faulty(n: i32) {
                    wait next;
                    print(10 / n);
                }
                """));
        vm.load(Source.of("m.script", """
                import lib;
                coroutine fn indexing(n: i32) {
                    wait next;
                    print([1][n]);
                }
                coroutine fn steady() {
                    wait next;
                    print("steady");
                }
                start lib.faulty(0);
                start steady();
                start indexing(5);
                """));

        var trap = catchThrowableOfType(ScriptTrap.class, () -> vm.advance(FRAME));

        assertThat(trap.kind()).isEqualTo(TrapKind.INTEGER_DIVISION_BY_ZERO);
        assertThat(trap.getSuppressed()).hasSize(1);
        assertThat(((ScriptTrap) trap.getSuppressed()[0]).kind()).isEqualTo(TrapKind.INDEX_OUT_OF_BOUNDS);
        assertThat(printed).containsExactly("steady");
        assertThat(vm.faultCount("lib")).isEqualTo(1);
        assertThat(vm.faultCount("m")).isEqualTo(1);
        assertThat(liveCoroutines(vm)).isZero();
        VmInvariants.check(vm);
    }

    /// A `start` whose first run traps leaves nothing on the scheduler's stack of first runs, whether a host call
    /// or a coroutine in a tick runs it: a host that catches the traps of thousands of such starts holds no ended
    /// coroutine for them.
    @Test
    void aStartThatTrapsLeavesNothingOnTheStackOfFirstRuns() {
        var vm = newVm(Engine.builder().build());
        vm.load(Source.of("m.script", """
                coroutine fn boom(z: i32) {
                    print("${1 / z}");
                    wait next;
                }
                coroutine fn starter() {
                    wait next;
                    start boom(0);
                }
                export fn bad() { start boom(0); }
                export fn many() {
                    for i in 0..5 {
                        start starter();
                    }
                }
                """));

        for (var call = 0; call < 2000; call++) {
            assertThatThrownBy(() -> vm.call("m", "bad")).isInstanceOf(ScriptTrap.class);
        }
        assertThat(firstRunDepth(vm)).isZero();
        VmInvariants.check(vm);
        for (var tick = 0; tick < 10; tick++) {
            vm.call("m", "many");
            assertThatThrownBy(() -> vm.advance(FRAME)).isInstanceOf(ScriptTrap.class);
        }

        assertThat(firstRunDepth(vm)).isZero();
        assertThat(liveCoroutines(vm)).isZero();
        VmInvariants.check(vm);
    }

    /// Once the coroutines a module started trapped 8 times in one tick, the module is blocked for the rest of the
    /// tick: its other coroutines are held until the next one.
    @Test
    void aBlockedModuleIsSkippedForTheRestOfTheTick() {
        var vm = newVm(Engine.builder().build());
        vm.load(Source.of("m.script", """
                var round = 0;
                coroutine fn faulty(n: i32) {
                    wait next;
                    print(10 / n);
                }
                coroutine fn steady() {
                    wait next;
                    print("steady ${round}");
                }
                var index = 0;
                while index < 8 {
                    start faulty(0);
                    index += 1;
                }
                start steady();
                export fn next() { round += 1; }
                """));

        var trap = catchThrowableOfType(ScriptTrap.class, () -> vm.advance(FRAME));
        assertThat(trap.getSuppressed()).hasSize(7);
        assertThat(printed).isEmpty();
        assertThat(liveCoroutines(vm)).isEqualTo(1);
        vm.call("m", "next");
        vm.advance(FRAME);

        assertThat(printed).containsExactly("steady 1");
        assertThat(vm.faultCount("m")).isEqualTo(8);
        VmInvariants.check(vm);
    }

    /// A disabled module's coroutines are held, whether it defines their function or started them; starting one
    /// traps `module disabled`; enabling the module lets the next tick resume them.
    @Test
    void aDisabledModulesCoroutinesAreHeldUntilItIsEnabled() {
        var vm = newVm(Engine.builder().build());
        vm.load(Source.of("lib.script", """
                export coroutine fn ticking(name: string) {
                    while true {
                        wait next;
                        print(name);
                    }
                }
                start ticking("lib");
                """));
        vm.load(Source.of("user.script", """
                import lib;
                start lib.ticking("user");
                export fn again() { start lib.ticking("again"); }
                """));

        vm.disableModule("user");
        vm.advance(FRAME);
        assertThat(printed).containsExactly("lib");
        vm.enableModule("user");
        vm.disableModule("lib");
        printed.clear();
        vm.advance(FRAME);
        assertThat(printed).isEmpty();
        var trap = catchThrowableOfType(ScriptTrap.class, () -> vm.call("user", "again"));
        assertThat(trap.kind()).isEqualTo(TrapKind.MODULE_DISABLED);
        vm.enableModule("lib");
        vm.advance(FRAME);

        assertThat(printed).containsExactly("lib", "user");
        assertThat(liveCoroutines(vm)).isEqualTo(2);
        VmInvariants.check(vm);
    }

    /// `cancelCoroutines` cancels the coroutines a module started or whose function it defines, and those waiting
    /// for them, and returns how many it cancelled; it refuses an unknown module.
    @Test
    void cancelCoroutinesCancelsAModulesCoroutines() {
        var vm = newVm(Engine.builder().build());
        vm.load(Source.of("lib.script", """
                export coroutine fn idle() { wait 1000.0; }
                start idle();
                """));
        vm.load(Source.of("user.script", """
                import lib;
                coroutine fn mine() { wait 1000.0; }
                coroutine fn waiter(c: Coroutine) { wait c; }
                start lib.idle();
                start waiter(start mine());
                """));
        vm.load(Source.of("other.script", """
                coroutine fn own() { wait 1000.0; }
                start own();
                """));
        assertThat(liveCoroutines(vm)).isEqualTo(5);

        assertThat(vm.cancelCoroutines("lib")).isEqualTo(2);
        assertThat(liveCoroutines(vm)).isEqualTo(3);
        assertThat(vm.cancelCoroutines("user")).isEqualTo(2);

        assertThat(liveCoroutines(vm)).isEqualTo(1);
        assertThat(vm.cancelCoroutines("user")).isZero();
        assertThatThrownBy(() -> vm.cancelCoroutines("missing")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> vm.cancelCoroutines(noName())).isInstanceOf(NullPointerException.class);
        VmInvariants.check(vm);
    }

    /// A failed installation cancels the coroutines its module started, and those waiting for them.
    @Test
    void aFailedInstallationCancelsTheCoroutinesItStarted() {
        var vm = newVm(Engine.builder().build());
        vm.load(Source.of("lib.script", """
                export coroutine fn idle() { wait 1000.0; }
                export coroutine fn waiter(c: Coroutine) { wait c; }
                export fn watch(c: Coroutine) { start waiter(c); }
                """));

        assertThatThrownBy(() -> vm.load(Source.of("m.script", """
                        import lib;
                        lib.watch(start lib.idle());
                        let zero = 0;
                        let broken = 1 / zero;
                        """))).isInstanceOf(ScriptTrap.class);

        assertThat(liveCoroutines(vm)).isZero();
        VmInvariants.check(vm);
    }

    /// The review's case: an `Error` leaves the tick while a coroutine that finished in it, `x`, still has waiters
    /// to resume. Its end already took them from it: the ended `x` references none, and at the next tick they go on
    /// as satisfied joins.
    @Test
    void anErrorLeavingATickLeavesNoWaiterOnAFinishedCoroutine() {
        var vm = newVm(Engine.builder().build());
        vm.load(Source.of("m.script", """
                coroutine fn first() { wait next; }
                coroutine fn middle(c: Coroutine) { wait c; }
                coroutine fn bomb(c: Coroutine) {
                    wait c;
                    let items = [1, 2];
                    print(items.length);
                }
                coroutine fn last(c: Coroutine) {
                    wait c;
                    print("last");
                }
                let y = start first();
                let x = start middle(y);
                let b = start bomb(y);
                start last(x);
                start last(x);
                """));
        var x = (CoroutineHandle) Objects.requireNonNull(VmInvariants.moduleVariable(vm, "m", "x"));

        withErrorAt(
                RuntimeHooks.ALLOCATION,
                () -> assertThatThrownBy(() -> vm.advance(FRAME)).isInstanceOf(InjectedError.class));

        assertThat(x.done()).isTrue();
        assertThat(x.frame()).isNull();
        vm.advance(FRAME);
        assertThat(printed).containsExactly("last", "last");
        assertThat(liveCoroutines(vm)).isZero();
        VmInvariants.check(vm);
    }

    /// The review's other case: an `Error` cuts the cascade of a cancel short, here while releasing what the second
    /// waiter of the cancelled coroutine holds. No coroutine that ended references a waiter or a child; the waiters
    /// left uncancelled are cancelled by the repair at the next host entry, the tick's.
    @Test
    void anErrorCuttingACascadeShortLeavesNoWaiterOnAnEndedCoroutine() {
        var vm = newVm(Engine.builder().build());
        vm.load(Source.of("m.script", """
                coroutine fn target() { wait 1000.0; }
                coroutine fn joiner(c: Coroutine) {
                    wait c;
                    print("joined");
                }
                fn nested(n: i32) -> List<List<i32>> { return [[n], [n + 1]]; }
                coroutine fn holding(c: Coroutine) {
                    var items = nested(2);
                    wait c;
                    print(items.length);
                }
                let p = start target();
                let w1 = start joiner(p);
                let w2 = start holding(p);
                let ww = start joiner(w1);
                export fn stop() { p.cancel(); }
                """));
        var handles = new ArrayList<CoroutineHandle>();
        for (var name : List.of("p", "w1", "w2", "ww")) {
            handles.add((CoroutineHandle) Objects.requireNonNull(VmInvariants.moduleVariable(vm, "m", name)));
        }

        withErrorAt(
                RuntimeHooks.CASCADE,
                () -> assertThatThrownBy(() -> vm.call("m", "stop")).isInstanceOf(InjectedError.class));

        for (var handle : handles) {
            if (handle.done()) {
                assertThat(handle.frame()).isNull();
            }
        }
        vm.advance(FRAME);
        assertThat(printed).isEmpty();
        assertThat(liveCoroutines(vm)).isZero();
        VmInvariants.check(vm);
    }

    /// An `Error` cutting the cascade of an owner's cancel short before it reaches the owner's child leaves the
    /// child live and disowned (design 3.3): the ended owner references it no more, and the repair at the next host
    /// entry cancels it, so that neither its result nor its bytes stay.
    @Test
    void anErrorCuttingACascadeShortLeavesTheOwnedChildToTheRepair() {
        var vm = newVm(Engine.builder().metering(true).build());
        vm.load(Source.of("m.script", """
                coroutine fn child() -> i32 {
                    wait next;
                    return 1;
                }
                coroutine fn owner() {
                    let r = wait child();
                    print(r);
                }
                let o = start owner();
                export fn stop() { o.cancel(); }
                """));
        var owner = (CoroutineHandle) Objects.requireNonNull(VmInvariants.moduleVariable(vm, "m", "o"));

        withErrorAt(
                RuntimeHooks.CASCADE,
                () -> assertThatThrownBy(() -> vm.call("m", "stop")).isInstanceOf(InjectedError.class));

        assertThat(owner.done()).isTrue();
        assertThat(owner.frame()).isNull();
        assertThat(liveCoroutines(vm)).isEqualTo(1);
        VmInvariants.check(vm);
        vm.advance(FRAME);
        assertThat(liveCoroutines(vm)).isZero();
        assertThat(printed).isEmpty();
        VmInvariants.check(vm);
    }

    /// An `Error` inside the end of a cancelled coroutine, before its status changes (the first reach of
    /// [RuntimeHooks#COROUTINE_END]) or after (the second), may leave its starting module's count of live
    /// coroutines off by one; the next host entry's recount rebuilds the counts from the live coroutines, so that
    /// they equal the live coroutines again and the cap holds.
    @ParameterizedTest
    @ValueSource(ints = {1, 2})
    void anErrorInsideAnEndLeavesTheCountsExactAfterTheRecount(int reach) {
        var vm = newVm(Engine.builder().metering(true).build());
        vm.setLimits(ResourceLimits.NONE.withMaxCoroutines(3));
        vm.load(Source.of("m.script", """
                coroutine fn idle() { wait next; wait 1000.0; }
                var first = start idle();
                export fn stop() { first.cancel(); }
                export fn begin() { start idle(); }
                """));

        withErrorAtReach(
                RuntimeHooks.COROUTINE_END,
                reach,
                () -> assertThatThrownBy(() -> vm.call("m", "stop")).isInstanceOf(InjectedError.class));
        vm.call("m", "begin");

        assertThat(VmInvariants.coroutineCount(vm, "m")).isEqualTo(liveCoroutines(vm));
        VmInvariants.check(vm);
        while (liveCoroutines(vm) < 3) {
            vm.call("m", "begin");
        }
        var trap = catchThrowableOfType(ScriptTrap.class, () -> vm.call("m", "begin"));
        assertThat(trap.kind()).isEqualTo(TrapKind.TOO_MANY_COROUTINES);
        assertThat(liveCoroutines(vm)).isEqualTo(3);
        VmInvariants.check(vm);
    }

    @SuppressWarnings("NullAway")
    private static String noName() {
        return null;
    }

    private Vm newVm(Engine engine) {
        return engine.newVm(printed::add);
    }

    private static int liveCoroutines(Vm vm) {
        return ApiAccess.factory().runtimeOf(vm).scheduler().liveCount();
    }

    /// Runs `action` with a hook that throws an [InjectedError] at the first time the thread reaches `point`.
    private static int firstRunDepth(Vm vm) {
        return ApiAccess.factory().runtimeOf(vm).scheduler().firstRunDepth();
    }

    private static void withErrorAt(String point, Runnable action) {
        withErrorAtReach(point, 1, action);
    }

    /// Runs `action` with a hook that throws an [InjectedError] at the `reach`th time the thread reaches `point`.
    private static void withErrorAtReach(String point, int reach, Runnable action) {
        var reached = new int[1];
        RuntimeHooks.install(at -> {
            if (at.equals(point) && ++reached[0] == reach) {
                throw new InjectedError();
            }
        });
        try {
            action.run();
        } finally {
            RuntimeHooks.remove();
        }
    }

    /// The JVM error a hook injects.
    private static final class InjectedError extends Error {

        private static final long serialVersionUID = 1L;
    }
}
