package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.runtime.VmInvariants;
import be.imgn.script.internal.runtime.support.Scheduler;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/// Joins and results of coroutines (milestone 10 design 2.3, 3.3, 4.5, 4.6): the order in which an end resumes its
/// waiters, joins of ended coroutines, cascades of thousands of joins, results of every kind delivered once, owned
/// children, the bound on a coroutine's list of waiters, and a waiter held by a disabled module.
@Timeout(value = 60, unit = TimeUnit.SECONDS)
class CoroutineJoinTest {

    /// The seconds of a tick of a 60 Hz game.
    private static final float FRAME = 1f / 60;

    private final List<String> printed = new ArrayList<>();

    /// An end resumes its waiters in their start order, whatever order they joined in.
    @Test
    void anEndResumesItsWaitersInStartOrder() {
        var vm = newVm(Engine.builder().build());
        vm.load(Source.of("m.script", """
                coroutine fn awaited() {
                    wait next;
                    wait next;
                }
                coroutine fn late(c: Coroutine) {
                    wait next;
                    wait c;
                    print("late");
                }
                coroutine fn early(c: Coroutine) {
                    wait c;
                    print("early");
                }
                let target = start awaited();
                start late(target);
                start early(target);
                """));

        vm.advance(FRAME);
        assertThat(printed).isEmpty();
        vm.advance(FRAME);

        assertThat(printed).containsExactly("late", "early");
        assertThat(liveCoroutines(vm)).isZero();
        VmInvariants.check(vm);
    }

    /// A join of a coroutine that finished goes on at once; a join of one that was cancelled cancels the waiter at
    /// once.
    @Test
    void aJoinOfAnEndedCoroutineGoesOnOrCancelsTheWaiterAtOnce() {
        var vm = newVm(Engine.builder().build());
        vm.load(Source.of("m.script", """
                coroutine fn quick() {}
                coroutine fn slow() { wait next; }
                coroutine fn waiter(c: Coroutine, name: string) {
                    wait c;
                    print(name);
                }
                var cancelled = start slow();
                cancelled.cancel();
                let finished = start waiter(start quick(), "finished");
                let afterCancel = start waiter(cancelled, "never");
                export fn afterCancelDone() -> bool { return afterCancel.done; }
                """));

        assertThat(printed).containsExactly("finished");
        assertThat(vm.call("m", "afterCancelDone")).isEqualTo(true);
        assertThat(liveCoroutines(vm)).isZero();
        VmInvariants.check(vm);
    }

    /// A chain of 10,000 coroutines, each waiting for the one before, ends without overflowing the stack, by a
    /// cancel and by a finish.
    @Test
    void aChainOfTenThousandJoinsEndsWithoutStackOverflow() {
        var vm = newVm(Engine.builder().build());
        vm.load(Source.of("m.script", """
                var handles: List<Coroutine> = [];
                var finished = 0;
                coroutine fn root(ticks: i32) {
                    var tick = 0;
                    while tick < ticks {
                        wait next;
                        tick += 1;
                    }
                }
                coroutine fn link(index: i32) {
                    wait handles[index];
                    finished += 1;
                }
                export fn build(n: i32, ticks: i32) {
                    handles = [start root(ticks)];
                    var index = 0;
                    while index < n {
                        handles.add(start link(index));
                        index += 1;
                    }
                }
                export fn cancelRoot() { handles[0].cancel(); }
                export fn lastDone() -> bool { return handles[handles.length - 1].done; }
                export fn finishedCount() -> i32 { return finished; }
                """));

        vm.call("m", "build", 10_000, 1000);
        assertThat(liveCoroutines(vm)).isEqualTo(10_001);
        vm.call("m", "cancelRoot");
        assertThat(vm.call("m", "lastDone")).isEqualTo(true);
        assertThat(liveCoroutines(vm)).isZero();
        assertThat(vm.call("m", "finishedCount")).isEqualTo(0);
        VmInvariants.check(vm);

        vm.call("m", "build", 10_000, 1);
        vm.advance(FRAME);
        assertThat(vm.call("m", "finishedCount")).isEqualTo(10_000);
        assertThat(liveCoroutines(vm)).isZero();
        VmInvariants.check(vm);
    }

    /// A join delivers a result of each kind once, owned by the waiter: a scalar, a string, a struct with a list, a
    /// sum type and a list; counts stay exact.
    @Test
    void resultsOfEveryKindAreDeliveredOnce() {
        var vm = newVm(Engine.builder().build());
        vm.load(Source.of("m.script", """
                struct Bag { name: string, items: List<i32>, weight: f32 }
                enum Shape { Circle(f32), Group(List<i32>), Empty }
                coroutine fn number() -> i32 { wait next; return 7; }
                coroutine fn bag() -> Bag {
                    var items = [1];
                    wait next;
                    items.add(2);
                    return Bag { name: "pack", items: items, weight: 2.5 };
                }
                coroutine fn shape(n: i32) -> Shape {
                    wait next;
                    if n > 0 { return Shape.Group([n]); }
                    return Shape.Empty;
                }
                coroutine fn list() -> List<string> { return ["a", "b"]; }
                coroutine fn main() {
                    let n = wait number();
                    let b = wait bag();
                    var s = wait shape(4);
                    let l = wait list();
                    match s {
                        Shape.Group(values) =>
                            print("${n} ${b.name} ${b.items.length} ${b.weight} ${values[0]} ${l[1]}"),
                        _ => print("wrong"),
                    }
                    s = wait shape(0);
                    print(s == Shape.Empty);
                }
                start main();
                """));

        for (var tick = 0; tick < 4; tick++) {
            vm.advance(FRAME);
            VmInvariants.check(vm);
        }

        assertThat(printed).containsExactly("7 pack 2 2.5 4 b", "true");
        assertThat(liveCoroutines(vm)).isZero();
    }

    /// Cancelling a waiter cancels the child its `wait f(args)` started.
    @Test
    void cancellingAWaiterCancelsItsOwnedChild() {
        var vm = newVm(Engine.builder().build());
        vm.load(Source.of("m.script", """
                coroutine fn child() {
                    var items = ["held"];
                    while true {
                        wait next;
                        print(items[0]);
                    }
                }
                coroutine fn parent() -> i32 {
                    wait child();
                    return 1;
                }
                let waiting = start parent();
                export fn cancel() { waiting.cancel(); }
                """));
        vm.advance(FRAME);
        assertThat(printed).containsExactly("held");
        assertThat(liveCoroutines(vm)).isEqualTo(2);

        vm.call("m", "cancel");
        VmInvariants.check(vm);
        vm.advance(FRAME);

        assertThat(printed).containsExactly("held");
        assertThat(liveCoroutines(vm)).isZero();
        VmInvariants.check(vm);
    }

    /// 1,000 waiters of one coroutine, each cancelled, leave its list of waiters at most twice its live waiters
    /// once more join: cancelled waiters are purged when the list doubles.
    @Test
    void cancelledWaitersLeaveTheListOfWaitersBounded() {
        var vm = newVm(Engine.builder().build());
        vm.load(Source.of("m.script", """
                var waiters: List<Coroutine> = [];
                coroutine fn forever() { while true { wait next; } }
                coroutine fn waiter(c: Coroutine) { wait c; }
                let target = start forever();
                export fn churn(n: i32) {
                    var index = 0;
                    while index < n {
                        let w = start waiter(target);
                        w.cancel();
                        index += 1;
                    }
                }
                export fn join(n: i32) {
                    var index = 0;
                    while index < n {
                        waiters.add(start waiter(target));
                        index += 1;
                    }
                }
                """));

        vm.call("m", "churn", 1000);
        vm.call("m", "join", 3);

        assertThat(scheduler(vm).listedWaiters()).isLessThanOrEqualTo(16);
        assertThat(liveCoroutines(vm)).isEqualTo(4);
        VmInvariants.check(vm);
    }

    /// A waiter held by its disabled starting module when the child it waits for finishes keeps waiting, the
    /// child's result held, until a tick after the module is enabled resumes it and it takes the result.
    @Test
    void aWaiterOfADisabledModuleTakesItsResultOnceEnabled() {
        var vm = newVm(Engine.builder().build());
        vm.load(Source.of("lib.script", """
                export coroutine fn items() -> List<i32> {
                    wait next;
                    return [1, 2, 3];
                }
                """));
        vm.load(Source.of("user.script", """
                import lib;
                export coroutine fn main() {
                    let values = wait lib.items();
                    print(values.length);
                }
                """));
        vm.load(Source.of("starter.script", """
                import user;
                start user.main();
                """));

        vm.disableModule("starter");
        vm.advance(FRAME);
        vm.advance(FRAME);
        assertThat(printed).isEmpty();
        assertThat(liveCoroutines(vm)).isEqualTo(1);
        VmInvariants.check(vm);
        vm.enableModule("starter");
        vm.advance(FRAME);

        assertThat(printed).containsExactly("3");
        assertThat(liveCoroutines(vm)).isZero();
        VmInvariants.check(vm);
    }

    private Vm newVm(Engine engine) {
        return engine.newVm(printed::add);
    }

    private static Scheduler scheduler(Vm vm) {
        return ApiAccess.factory().runtimeOf(vm).scheduler();
    }

    private static int liveCoroutines(Vm vm) {
        return scheduler(vm).liveCount();
    }
}
