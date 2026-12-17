package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.runtime.VmInvariants;
import be.imgn.script.internal.runtime.support.RuntimeHooks;
import be.imgn.script.internal.runtime.support.Scheduler;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/// Transactions that start, resume, cancel or advance coroutines (milestone 10 design 7.4): a rollback puts the
/// scheduler back, its list, counts, clock and tick, and every coroutine the action changed, with the counted
/// values their frames hold; a commit keeps every change. After each rollback the recount equals the running counts
/// ([VmInvariants]) and the scheduler is as it was before the transaction.
@Timeout(value = 30, unit = TimeUnit.SECONDS)
class CoroutineTransactionTest {

    /// The seconds of a tick of a 60 Hz game.
    private static final float FRAME = 1f / 60;

    private final List<String> printed = new ArrayList<>();

    @Test
    void aRollbackDiscardsTheCoroutinesTheActionStarted() {
        var vm = newVm(Engine.builder().build());
        vm.load(Source.of("m.script", """
                coroutine fn keep(items: List<i32>) {
                    wait next;
                    print(items.length);
                }
                export fn begin() { start keep([1, 2, 3]); }
                """));
        var before = scheduler(vm).describe();

        rollBack(vm, () -> vm.call("m", "begin"));

        assertThat(scheduler(vm).describe()).isEqualTo(before);
        assertThat(scheduler(vm).liveCount()).isZero();
        VmInvariants.check(vm);
        vm.advance(FRAME);
        assertThat(printed).isEmpty();
    }

    @Test
    void aCommitKeepsTheCoroutinesTheActionStartedAndResumed() {
        var vm = newVm(Engine.builder().build());
        vm.load(Source.of("m.script", """
                coroutine fn steps(items: List<i32>) {
                    wait next;
                    print(items.length);
                    wait next;
                    print("done");
                }
                export fn begin() { start steps([1, 2, 3]); }
                """));

        vm.transaction(() -> {
            vm.call("m", "begin");
            vm.advance(FRAME);
        });
        VmInvariants.check(vm);
        vm.advance(FRAME);

        assertThat(printed).containsExactly("3", "done");
        assertThat(scheduler(vm).liveCount()).isZero();
        VmInvariants.check(vm);
    }

    /// A resume that changes a collection of its frame in place, then traps inside a transaction, leaves the
    /// collection as it was and the coroutine suspended where it was: the journal's hold made the change copy
    /// first.
    @Test
    void aRolledBackResumeLeavesItsFramesCollectionsUnchanged() {
        var vm = newVm(Engine.builder().build());
        vm.load(Source.of("m.script", """
                var failing = false;
                coroutine fn grower() {
                    var items = [1, 2, 3];
                    wait next;
                    items.add(4);
                    print(items.length);
                    if failing {
                        let empty: List<i32> = [];
                        print(empty[0]);
                    }
                    wait next;
                }
                start grower();
                export fn failNext() { failing = true; }
                """));
        var before = scheduler(vm).describe();

        var trap = catchThrowableOfType(
                ScriptTrap.class,
                () -> vm.transaction(() -> {
                    vm.call("m", "failNext");
                    vm.advance(FRAME);
                }));

        assertThat(trap.kind()).isEqualTo(TrapKind.INDEX_OUT_OF_BOUNDS);
        assertThat(scheduler(vm).describe()).isEqualTo(before);
        VmInvariants.check(vm);
        vm.advance(FRAME);
        assertThat(printed).containsExactly("4", "4");
        VmInvariants.check(vm);
    }

    /// The review's case: a coroutine cancelled inside a transaction whose `advance` then compacts the list is back
    /// in the list after the rollback, and resumes at the next tick.
    @Test
    void aCancelAndACompactionRollBack() {
        var vm = newVm(Engine.builder().build());
        vm.load(Source.of("m.script", """
                coroutine fn looping() {
                    while true {
                        wait next;
                        print("a");
                    }
                }
                let handle = start looping();
                export fn stop() { handle.cancel(); }
                """));
        var before = scheduler(vm).describe();

        rollBack(vm, () -> {
            vm.call("m", "stop");
            vm.advance(FRAME);
        });

        assertThat(scheduler(vm).describe()).isEqualTo(before);
        VmInvariants.check(vm);
        vm.advance(FRAME);
        assertThat(printed).containsExactly("a");
        VmInvariants.check(vm);
    }

    /// The clock and the tick roll back: a wait of one second is not shortened by a rolled-back advance.
    @Test
    void theClockRollsBack() {
        var vm = newVm(Engine.builder().build());
        vm.load(Source.of("m.script", """
                coroutine fn delayed() {
                    wait 1.0;
                    print("resumed");
                }
                start delayed();
                """));

        rollBack(vm, () -> vm.advance(0.6f));
        vm.advance(0.6f);
        assertThat(printed).isEmpty();
        vm.advance(0.6f);

        assertThat(printed).containsExactly("resumed");
        VmInvariants.check(vm);
    }

    /// A transaction that touches no coroutine makes no journal, committed or rolled back, with ticks in it, in a VM
    /// without coroutines and in one holding a suspended coroutine that is not due; the clock still rolls back. A
    /// transaction that starts a coroutine makes one.
    @Test
    void aTransactionWithoutCoroutineActivityMakesNoJournal() {
        var vm = newVm(Engine.builder().build());
        vm.load(Source.of("m.script", """
                var hits = 0;
                coroutine fn delayed() {
                    wait 10.0;
                    print("resumed");
                }
                export fn hit() { hits += 1; }
                export fn begin() { start delayed(); }
                """));
        var scheduler = scheduler(vm);

        vm.transaction(() -> {
            vm.call("m", "hit");
            vm.advance(FRAME);
        });
        rollBack(vm, () -> vm.advance(0.5f));
        assertThat(scheduler.journalsMade()).isZero();

        vm.call("m", "begin");
        rollBack(vm, () -> {
            vm.call("m", "hit");
            vm.advance(9.0f);
        });
        vm.transaction(() -> vm.call("m", "hit"));
        assertThat(scheduler.journalsMade()).isZero();
        VmInvariants.check(vm);

        vm.transaction(() -> vm.call("m", "begin"));
        assertThat(scheduler.journalsMade()).isEqualTo(1);
        vm.advance(9.5f);
        assertThat(printed).isEmpty();
        vm.advance(0.5f);
        assertThat(printed).containsExactly("resumed", "resumed");
        VmInvariants.check(vm);
    }

    /// A coroutine that finishes inside a rolled-back transaction, and the waiter that took its result, are both
    /// back where they were: the next tick finishes the child and delivers its result again.
    @Test
    void anEndAndATakenResultRollBack() {
        var vm = newVm(Engine.builder().build());
        vm.load(Source.of("m.script", """
                coroutine fn child() -> List<i32> {
                    wait next;
                    return [1, 2];
                }
                coroutine fn parent() {
                    let items = wait child();
                    print(items.length);
                    wait next;
                }
                start parent();
                """));
        var before = scheduler(vm).describe();

        rollBack(vm, () -> vm.advance(FRAME));

        assertThat(printed).containsExactly("2");
        assertThat(scheduler(vm).describe()).isEqualTo(before);
        VmInvariants.check(vm);
        vm.advance(FRAME);
        assertThat(printed).containsExactly("2", "2");
        VmInvariants.check(vm);
    }

    /// A join made inside a rolled-back action leaves no waiter behind on the coroutine it joined.
    @Test
    void aRolledBackJoinLeavesNoWaiter() {
        var vm = newVm(Engine.builder().build());
        vm.load(Source.of("m.script", """
                coroutine fn target() { wait 1000.0; }
                let awaited = start target();
                coroutine fn joiner() {
                    wait awaited;
                    print("joined");
                }
                export fn join() { start joiner(); }
                export fn stop() { awaited.cancel(); }
                """));

        rollBack(vm, () -> vm.call("m", "join"));

        assertThat(scheduler(vm).listedWaiters()).isZero();
        assertThat(scheduler(vm).liveCount()).isEqualTo(1);
        VmInvariants.check(vm);
        vm.call("m", "stop");
        vm.advance(FRAME);
        assertThat(printed).isEmpty();
        assertThat(scheduler(vm).liveCount()).isZero();
        VmInvariants.check(vm);
    }

    /// A cancel's cascade inside a rolled-back transaction is undone: the waiters it cancelled wait again, and the
    /// rollback runs no cascade of its own.
    @Test
    void aCascadeRollsBack() {
        var vm = newVm(Engine.builder().build());
        vm.load(Source.of("m.script", """
                coroutine fn child() -> string {
                    wait next;
                    return "result";
                }
                coroutine fn parent() {
                    let text = wait child();
                    print(text);
                }
                let parentHandle = start parent();
                export fn stop() { parentHandle.cancel(); }
                """));
        var before = scheduler(vm).describe();

        rollBack(vm, () -> vm.call("m", "stop"));

        assertThat(scheduler(vm).describe()).isEqualTo(before);
        assertThat(scheduler(vm).liveCount()).isEqualTo(2);
        VmInvariants.check(vm);
        vm.advance(FRAME);
        assertThat(printed).containsExactly("result");
        VmInvariants.check(vm);
    }

    /// The counts of live coroutines by starting module roll back exactly: after a rolled-back transaction that
    /// started as many as the cap allows, the module can start as many again, and no more.
    @Test
    void theCountsRollBackExactly() {
        var vm = newVm(Metering.METERED.builder().build());
        vm.setLimits(ResourceLimits.NONE.withMaxCoroutines(2));
        vm.load(Source.of("m.script", """
                coroutine fn idle() { wait next; }
                export fn begin() { start idle(); }
                """));
        var size = vm.size();

        rollBack(vm, () -> {
            vm.call("m", "begin");
            vm.call("m", "begin");
        });

        assertThat(vm.size()).isEqualTo(size);
        VmInvariants.check(vm);
        vm.call("m", "begin");
        vm.call("m", "begin");
        var trap = catchThrowableOfType(ScriptTrap.class, () -> vm.call("m", "begin"));
        assertThat(trap.kind()).isEqualTo(TrapKind.TOO_MANY_COROUTINES);
        VmInvariants.check(vm);
    }

    /// A trap of the action's script code rolls the coroutines back as a host exception does.
    @Test
    void aTrapRollsBack() {
        var vm = newVm(Engine.builder().build());
        vm.load(Source.of("m.script", """
                coroutine fn idle() { wait next; }
                export fn startThenTrap() {
                    start idle();
                    let empty: List<i32> = [];
                    print(empty[0]);
                }
                """));

        var trap = catchThrowableOfType(ScriptTrap.class, () -> vm.transaction(() -> vm.call("m", "startThenTrap")));

        assertThat(trap.kind()).isEqualTo(TrapKind.INDEX_OUT_OF_BOUNDS);
        assertThat(scheduler(vm).liveCount()).isZero();
        VmInvariants.check(vm);
    }

    /// An `Error` inside a resume leaves the counts dirty: the rollback drops what the frames hold instead of
    /// releasing it, and the recount that follows sets every count, the frames' included.
    @Test
    void anErrorInsideAResumeRollsBackWithARecount() {
        var vm = newVm(Engine.builder().build());
        vm.load(Source.of("m.script", """
                coroutine fn allocating(items: List<i32>) {
                    wait next;
                    let more = [1, 2];
                    print(items.length + more.length);
                    wait next;
                }
                start allocating([1, 2, 3]);
                """));
        var before = scheduler(vm).describe();

        withErrorAt(
                RuntimeHooks.ALLOCATION,
                () -> assertThatThrownBy(() -> vm.transaction(() -> vm.advance(FRAME)))
                        .isInstanceOf(InjectedError.class));

        assertThat(scheduler(vm).describe()).isEqualTo(before);
        VmInvariants.check(vm);
        vm.advance(FRAME);
        assertThat(printed).containsExactly("5");
        VmInvariants.check(vm);
    }

    /// A reload keeps the scheduler in its journal: a reload whose initialiser starts a coroutine, then traps,
    /// leaves the scheduler as it was, its coroutine discarded (design 6.4).
    @Test
    void aReloadThatFailsAfterItsInitialiserStartedACoroutineRollsTheSchedulerBack() {
        var vm = newVm(Engine.builder().build());
        var text = "coroutine fn idle() { wait next; }\nexport fn begin() { start idle(); }\n";
        vm.load(Source.of("m.script", text));
        vm.call("m", "begin");
        vm.advance(FRAME);
        var before = VmInvariants.schedulerState(vm);
        var bytes = vm.save();

        assertThatThrownBy(() -> vm.reload(
                        List.of(Source.of("m.script", text + "let started = start idle();\nlet broken = [1][5];\n"))))
                .isInstanceOf(ScriptTrap.class);

        assertThat(VmInvariants.schedulerState(vm)).isEqualTo(before);
        assertThat(vm.save()).isEqualTo(bytes);
        VmInvariants.check(vm);
        vm.advance(FRAME);
        VmInvariants.check(vm);
    }

    /// Runs `action` in a transaction that the host aborts once it ran, and checks that it rolled back.
    private static void rollBack(Vm vm, Runnable action) {
        assertThatThrownBy(() -> vm.transaction(() -> {
                    action.run();
                    throw new AbortedAction();
                }))
                .isInstanceOf(AbortedAction.class);
    }

    private Vm newVm(Engine engine) {
        return engine.newVm(printed::add);
    }

    private static Scheduler scheduler(Vm vm) {
        return ApiAccess.factory().runtimeOf(vm).scheduler();
    }

    /// Runs `action` with a hook that throws an [InjectedError] at the first time the thread reaches `point`.
    private static void withErrorAt(String point, Runnable action) {
        var thrown = new boolean[1];
        RuntimeHooks.install(reached -> {
            if (reached.equals(point) && !thrown[0]) {
                thrown[0] = true;
                throw new InjectedError();
            }
        });
        try {
            action.run();
        } finally {
            RuntimeHooks.remove();
        }
    }

    /// The host exception that aborts a transaction.
    private static final class AbortedAction extends RuntimeException {

        private static final long serialVersionUID = 1L;
    }

    /// The JVM error a hook injects.
    private static final class InjectedError extends Error {

        private static final long serialVersionUID = 1L;
    }
}
