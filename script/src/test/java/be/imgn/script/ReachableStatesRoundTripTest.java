package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.internal.runtime.VmInvariants;
import be.imgn.script.internal.runtime.support.RuntimeHooks;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/// Every coroutine state the VM can reach round-trips (milestone 10 design 6.3; reviews, round 1 B3, round 2 B2 and
/// M13): saved, it restores into a new VM that saves the same bytes and keeps its invariants, and the two VMs then
/// print the same lines over the next ticks and save the same bytes again. Each case reaches its state with scripts
/// and host calls alone, so that no state a script makes leaves its save unloadable.
@Timeout(60)
class ReachableStatesRoundTripTest {

    private static final float FRAME = 1f / 60;

    private static final int TICKS = 6;

    private static final Engine ENGINE = Engine.builder().build();

    /// A loop over a map that suspends, started once the host removed entries, so that the map it holds has removed
    /// entries before the one it is at; each iteration does work the meter counts.
    private static final String MAP_LOOP = """
            var scores: Map<string, i32> = ["a": 1, "b": 2, "c": 3, "d": 4, "e": 5];
            coroutine fn visit() {
                for name, score in scores {
                    wait next;
                    var total = 0;
                    for i in 0..score * 10 {
                        total += i;
                    }
                    print("${name} ${score} ${total}");
                }
            }
            export fn drop(name: string) {
                scores.remove(name);
            }
            export fn begin() {
                start visit();
            }
            """;

    private final List<String> printed = new ArrayList<>();

    /// The sources the last VM loaded.
    private List<Source> loaded = List.of();

    @Test
    void aFrameHoldingAHandleToItsOwnCoroutine() {
        var vm = load(ENGINE, Source.of("m.script", """
                var handles: List<Coroutine> = [];
                coroutine fn selfish() {
                    wait next;
                    let me = handles[0];
                    wait next;
                    print(me.done);
                }
                handles.add(start selfish());
                """));
        vm.advance(FRAME);

        assertRoundTrips(ENGINE, vm, List.of("false"));
    }

    @Test
    void aJoinCycle() {
        var vm = load(ENGINE, Source.of("m.script", """
                var handles: List<Coroutine> = [];
                coroutine fn first() {
                    wait next;
                    wait handles[1];
                    print("first");
                }
                coroutine fn second() {
                    wait next;
                    wait handles[0];
                    print("second");
                }
                handles.add(start first());
                handles.add(start second());
                """));
        vm.advance(FRAME);

        assertRoundTrips(ENGINE, vm, List.of());
    }

    @Test
    void anInfiniteDeadline() {
        var vm = load(ENGINE, Source.of("m.script", """
                coroutine fn forever() {
                    wait 1.0 / 0.0;
                    print("never");
                }
                start forever();
                """));

        assertRoundTrips(ENGINE, vm, List.of());
    }

    /// The awaited coroutine, started by `lib`, finishes while its waiter's module is disabled: a satisfied join,
    /// which the first tick after the module is enabled resumes (a restore enables every module).
    @Test
    void aSatisfiedJoinOfADisabledModule() {
        var lib = Source.of("lib.script", """
                coroutine fn work() {
                    wait next;
                }
                export fn begin() -> Coroutine {
                    return start work();
                }
                """);
        var user = Source.of("user.script", """
                import lib;
                coroutine fn waiter(c: Coroutine) {
                    wait c;
                    print("satisfied");
                }
                start waiter(lib.begin());
                """);
        var vm = load(ENGINE, lib, user);
        vm.disableModule("user");
        vm.advance(FRAME);
        vm.enableModule("user");

        assertRoundTrips(ENGINE, vm, List.of("satisfied"), lib, user);
    }

    /// An owner held because the module that started it is disabled, while the child it started finished: with
    /// its result (status 2), or without one for a child returning `()`.
    @Test
    void anOwnerHeldWhileItsChildFinished() {
        var lib = Source.of("lib.script", """
                coroutine fn child() -> i32 {
                    wait next;
                    return 5;
                }
                coroutine fn quiet() {
                    wait next;
                }
                export coroutine fn owner() {
                    let r = wait child();
                    print(r);
                }
                export coroutine fn unitOwner() {
                    wait quiet();
                    print("quiet done");
                }
                """);
        var starter = Source.of("starter.script", """
                import lib;
                start lib.owner();
                start lib.unitOwner();
                """);
        var vm = load(ENGINE, lib, starter);
        vm.disableModule("starter");
        vm.advance(FRAME);
        vm.enableModule("starter");

        assertRoundTrips(ENGINE, vm, List.of("5", "quiet done"), lib, starter);
    }

    @Test
    void aCoroutineStartedFromAModuleScopedConsoleLine() {
        var source = Source.of("m.script", """
                coroutine fn count(first: i32) {
                    var n = first;
                    while n < first + 3 {
                        wait next;
                        print(n);
                        n += 1;
                    }
                }
                """);
        var vm = load(ENGINE, source);
        vm.console("m", "start count(4);");

        assertRoundTrips(ENGINE, vm, List.of("4", "5", "6"), source);
    }

    /// A coroutine a reload reset waits in state 0 for the next tick; saved before it, it restarts after the
    /// restore.
    @Test
    void aCoroutineResetAndSavedBeforeTheNextTick() {
        var vm = load(ENGINE, Source.of("m.script", """
                coroutine fn walk(n: i32) {
                    wait next;
                    print("old ${n}");
                }
                start walk(1);
                """));
        var edited = Source.of("m.script", """
                coroutine fn walk(n: i32) {
                    wait next;
                    print("new ${n}");
                }
                """);
        vm.reload(
                List.of(edited),
                mismatch -> mismatch instanceof Mismatch.CoroutineChanged ? Resolution.reset() : Resolution.fail());
        VmInvariants.check(vm);

        assertRoundTrips(ENGINE, vm, List.of("new 1"), edited);
    }

    /// An `Error` ends a resumed frame as trapped without running its end's cascade: its waiter, joined to an
    /// ended entry (status 3), is cancelled by the next tick.
    @Test
    void aWaiterOfAFrameEndedByAnError() {
        var vm = load(ENGINE, Source.of("m.script", """
                coroutine fn victim() {
                    wait next;
                    let more = [1, 2];
                    print(more.length);
                    wait next;
                }
                coroutine fn waiter(c: Coroutine) {
                    wait c;
                    print("never");
                }
                start waiter(start victim());
                """));
        RuntimeHooks.install(reached -> {
            if (reached.equals(RuntimeHooks.ALLOCATION)) {
                throw new InjectedError();
            }
        });
        try {
            assertThatThrownBy(() -> vm.advance(FRAME)).isInstanceOf(InjectedError.class);
        } finally {
            RuntimeHooks.remove();
        }
        VmInvariants.check(vm);

        assertRoundTrips(ENGINE, vm, List.of());
    }

    /// A loop over a map with removed entries saves its entry index as the entry's live ordinal.
    @Test
    void aMapLoopAfterRemovals() {
        var source = Source.of("m.script", MAP_LOOP);
        var vm = load(ENGINE, source);
        vm.call("m", "drop", "b");
        vm.call("m", "begin");
        vm.advance(FRAME);
        vm.call("m", "drop", "d");

        assertRoundTrips(ENGINE, vm, List.of("c 3 435", "d 4 780", "e 5 1225"), source);
    }

    /// Metered, a restored map loop after removals charges what the never-saved one charges: under each budget,
    /// tight enough that the ticks run out of their share, both VMs print the same lines and traps.
    @Test
    void aRestoredMapLoopChargesWhatTheNeverSavedOneCharges() {
        var engine = Engine.builder().metering(true).build();
        var source = Source.of("m.script", MAP_LOOP);
        var outcomes = new HashSet<List<String>>();
        for (var budget = 5L; budget <= 200L; budget += 5L) {
            printed.clear();
            var vm = load(engine, source);
            vm.call("m", "drop", "b");
            vm.call("m", "begin");
            vm.advance(FRAME);
            var limits = ResourceLimits.DEFAULT.withExecutionBudget(budget);
            vm.setLimits(limits);
            var bytes = vm.save();
            var restoredOutput = new ArrayList<String>();
            var restored = engine.newVm(restoredOutput::add);
            restored.setLimits(limits);
            restored.restore(SavedVm.parse(bytes), engine.compileAll(List.of(source), restored.definitions()));
            VmInvariants.check(restored);
            var before = printed.size();

            for (var tick = 0; tick < TICKS; tick++) {
                advance(vm, printed);
                advance(restored, restoredOutput);
            }

            var after = List.copyOf(printed.subList(before, printed.size()));
            assertThat(restoredOutput).as("budget " + budget).isEqualTo(after);
            assertThat(restored.save()).as("budget " + budget).isEqualTo(vm.save());
            VmInvariants.check(restored);
            outcomes.add(after);
        }
        assertThat(outcomes).as("runs that the budgets change").hasSizeGreaterThan(1);
    }

    private Vm load(Engine engine, Source... sources) {
        var vm = engine.newVm(printed::add);
        loaded = List.of(sources);
        vm.loadAll(loaded);
        return vm;
    }

    /// Advances `vm` by a frame, recording a tick's trap in `output`.
    private static void advance(Vm vm, List<String> output) {
        try {
            vm.advance(FRAME);
        } catch (ScriptTrap trap) {
            output.add("trap: " + trap.getMessage() + " and " + trap.getSuppressed().length + " more");
        }
    }

    /// Saves `vm`, restores the save into a new VM of `engine` with `sources` compiled (those it loaded when none
    /// is given), and checks the new VM; then runs [#TICKS] ticks on both, which print
    /// `expected`, and checks that they save the same bytes.
    private void assertRoundTrips(Engine engine, Vm vm, List<String> expected, Source... sources) {
        var modules = sources.length > 0 ? List.of(sources) : loaded;
        var bytes = vm.save();
        var restoredOutput = new ArrayList<String>();
        var restored = engine.newVm(restoredOutput::add);
        restored.restore(SavedVm.parse(bytes), engine.compileAll(modules, restored.definitions()));
        VmInvariants.check(restored);
        assertThat(restored.save()).isEqualTo(bytes);
        var before = printed.size();

        for (var tick = 0; tick < TICKS; tick++) {
            vm.advance(FRAME);
            restored.advance(FRAME);
        }

        assertThat(printed.subList(before, printed.size())).isEqualTo(expected);
        assertThat(restoredOutput).isEqualTo(expected);
        VmInvariants.check(vm);
        VmInvariants.check(restored);
        assertThat(restored.save()).isEqualTo(vm.save());
    }

    /// The JVM error a hook injects.
    private static final class InjectedError extends Error {

        private static final long serialVersionUID = 1L;
    }
}
