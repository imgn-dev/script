package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.runtime.VmInvariants;
import be.imgn.script.internal.runtime.support.RuntimeHooks;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/// The repair of coroutines after an `Error` (milestone 10 design 3.3): an `Error` injected at each point of an
/// end, of a cascade and of a `start`, once, twice in a row (the end's own retry failing too), or twice and once
/// more in the repair at the next host entry, inside a cancel, a tick and a `start`, each also inside a
/// transaction, leaves no end pending when the end's own retry succeeds, and the VM consistent once the next host
/// entry repaired it: no coroutine running, half-ended or left on the stack of first runs between calls, every join
/// referencing its coroutine, the counts those of the live coroutines and the VM size the walk's; ticks then end
/// every coroutine, and `cancelCoroutines` and a save and restore work. A transaction that an `Error` left rolls
/// its coroutines back as they were; one whose rollback an `Error` cuts short leaves the VM unusable (design 7.4,
/// TX8).
@Timeout(value = 120, unit = TimeUnit.SECONDS)
class CoroutineRepairTest {

    /// The seconds of a tick of a 60 Hz game.
    private static final float FRAME = 1f / 60;

    /// The most ticks the coroutines of [#MODULE] need to end.
    private static final int TICKS = 8;

    /// The most times a test reaches one hook point.
    private static final int REACHES = 14;

    private static final String MODULE = """
            coroutine fn child() -> List<i32> {
                var items = [1, 2];
                wait next;
                wait next;
                return items;
            }
            coroutine fn owner() {
                let items = wait child();
                print("owner ${items.length}");
            }
            coroutine fn target() {
                wait next;
                wait next;
            }
            coroutine fn joiner(c: Coroutine) {
                wait c;
                print("joined");
            }
            var t = start target();
            var o = start owner();
            var j1 = start joiner(t);
            var j2 = start joiner(o);
            export fn stop() {
                t.cancel();
                o.cancel();
            }
            export fn begin() {
                start joiner(start owner());
            }
            """;

    private static final List<String> COROUTINE_POINTS =
            List.of(RuntimeHooks.COROUTINE_END, RuntimeHooks.CASCADE, RuntimeHooks.COROUTINE_START);

    /// The code a reload or a restore changes: `walk`, whose coroutine a `watch` joins, beside an owner waiting for
    /// its child.
    private static final String OLD_CODE = """
            coroutine fn walk(n: i32) {
                wait next;
                wait next;
                print("old ${n}");
            }
            coroutine fn watch(c: Coroutine) {
                wait c;
                print("watched");
            }
            coroutine fn child() -> List<i32> {
                var items = [1, 2];
                wait next;
                return items;
            }
            coroutine fn owner() {
                let items = wait child();
                print("owner ${items.length}");
            }
            var w = start walk(1);
            var x = start watch(w);
            var o = start owner();
            """;

    /// [#OLD_CODE] with `walk` edited, whose coroutines a migration answers.
    private static final String NEW_CODE = OLD_CODE.replace("print(\"old ${n}\");", "print(\"new ${n}\");");

    /// A module whose list holds handles: ended ones of `quick`, whose body is `%s`, and a live one of `slow`.
    private static final String HANDLES = """
            var hs: List<Coroutine> = [];
            coroutine fn quick() { %s }
            coroutine fn slow() { wait next; }
            export fn fill() {
                for i in 0..3 {
                    hs.add(start quick());
                }
                hs.add(start slow());
            }
            export fn ended() -> i32 {
                var n = 0;
                for h in hs {
                    if h.done {
                        n += 1;
                    }
                }
                return n;
            }
            """;

    private final List<String> printed = new ArrayList<>();

    static Stream<Arguments> faults() {
        var arguments = new ArrayList<Arguments>();
        for (var action : List.of("stop", "tick", "begin")) {
            for (var inTransaction : List.of(false, true)) {
                for (var point : COROUTINE_POINTS) {
                    for (var reach = 1; reach <= REACHES; reach++) {
                        for (var errors : Errors.values()) {
                            arguments.add(Arguments.of(action, inTransaction, point, reach, errors));
                        }
                    }
                }
            }
        }
        return arguments.stream();
    }

    /// An `Error` at the `reach`th time `action` reaches `point`, inside a transaction if `inTransaction`, and as
    /// many more as `errors` says, leaves a VM that repairs itself at its next host entry.
    @ParameterizedTest(name = "{0} in transaction {1} at {2} #{3}, {4}")
    @MethodSource("faults")
    void anErrorAnywhereInAnEndIsRepaired(
            String action, boolean inTransaction, String point, int reach, Errors errors) {
        var engine = Engine.builder().metering(true).build();
        var vm = engine.newVm(printed::add);
        vm.setLimits(ResourceLimits.NONE.withMaxCoroutines(8));
        vm.load(Source.of("m.script", MODULE));
        vm.advance(FRAME);
        var scheduler = ApiAccess.factory().runtimeOf(vm).scheduler();
        var before = scheduler.describe();
        var injector = new Injector(point, reach);

        var escaped = injector.during(errors != Errors.ONCE, () -> run(vm, action, inTransaction));
        if (VmInvariants.failed(vm)) {
            assertThat(inTransaction).isTrue();
            assertThatThrownBy(() -> vm.advance(FRAME)).hasMessageContaining("transaction rollback failed");
            return;
        }
        if (inTransaction && escaped) {
            assertThat(scheduler.describe()).isEqualTo(before);
        }
        if (errors == Errors.ONCE) {
            assertThat(scheduler.endPending()).isFalse();
        }
        if (errors == Errors.IN_REPAIR) {
            injector.armAtNextPoint();
            injector.during(false, () -> advance(vm));
        }
        VmInvariants.check(vm);
        vm.advance(FRAME);
        VmInvariants.check(vm);
        for (var tick = 0; tick < TICKS; tick++) {
            vm.advance(FRAME);
            VmInvariants.check(vm);
        }

        assertThat(liveCoroutines(vm)).isZero();
        vm.call("m", "begin");
        VmInvariants.check(vm);
        var bytes = vm.save();
        var restored = engine.newVm(printed::add);
        restored.restore(
                SavedVm.parse(bytes),
                engine.compileAll(List.of(Source.of("m.script", MODULE)), restored.definitions()));
        VmInvariants.check(restored);
        assertThat(restored.save()).isEqualTo(bytes);
        assertThat(restored.cancelCoroutines("m")).isEqualTo(3);
        VmInvariants.check(restored);
        assertThat(vm.cancelCoroutines("m")).isEqualTo(3);
        VmInvariants.check(vm);
    }

    /// An `Error` that cuts short the undoing of a failed installation, here in the end of a coroutine its
    /// initialiser started, leaves the VM unusable, as a failed rollback does, rather than half-installed.
    @Test
    void anErrorUndoingAFailedInstallationLeavesTheVmUnusable() {
        var vm = Engine.builder().build().newVm(printed::add);
        vm.load(Source.of("lib.script", "export coroutine fn idle() { wait next; }"));
        var thrown = new ArrayList<Throwable>();

        withErrors(RuntimeHooks.COROUTINE_END, 1, true, () -> {
            try {
                vm.load(Source.of("m.script", """
                        import lib;
                        start lib.idle();
                        var zero = 0;
                        var broken = 1 / zero;
                        """));
            } catch (InjectedError | ScriptTrap failure) {
                thrown.add(failure);
            }
        });

        assertThat(thrown).singleElement().isInstanceOf(InjectedError.class);
        assertThat(VmInvariants.failed(vm)).isTrue();
    }

    /// An `Error` that cuts short the rollback of a transaction an `Error` inside a coroutine's end left leaves the
    /// VM unusable (design 7.4, TX8); the rollback itself leaves the repair nothing to do, no hook point of a
    /// coroutine being reached after it began, since it forgets the work the action's `Error` left.
    @Test
    void anErrorInATransactionsRollbackLeavesTheVmUnusable() {
        var vm = Engine.builder().metering(true).build().newVm(printed::add);
        vm.load(Source.of("m.script", MODULE));
        vm.advance(FRAME);
        var afterRollback = new ArrayList<String>();
        RuntimeHooks.install(point -> {
            if (point.equals(RuntimeHooks.TRANSACTION_ROLLBACK) || !afterRollback.isEmpty()) {
                afterRollback.add(point);
            }
            if (point.equals(RuntimeHooks.CASCADE) && afterRollback.isEmpty()) {
                throw new InjectedError();
            }
        });
        try {
            assertThatThrownBy(() -> vm.transaction(() -> vm.call("m", "stop"))).isInstanceOf(InjectedError.class);
        } finally {
            RuntimeHooks.remove();
        }
        assertThat(afterRollback).first().isEqualTo(RuntimeHooks.TRANSACTION_ROLLBACK);
        assertThat(afterRollback).doesNotContainAnyElementsOf(COROUTINE_POINTS);
        VmInvariants.check(vm);

        RuntimeHooks.install(point -> {
            if (point.equals(RuntimeHooks.TRANSACTION_ROLLBACK) || point.equals(RuntimeHooks.CASCADE)) {
                throw new InjectedError();
            }
        });
        try {
            assertThatThrownBy(() -> vm.transaction(() -> vm.call("m", "stop"))).isInstanceOf(InjectedError.class);
        } finally {
            RuntimeHooks.remove();
        }

        assertThat(VmInvariants.failed(vm)).isTrue();
        assertThatThrownBy(() -> vm.advance(FRAME)).hasMessageContaining("transaction rollback failed");
    }

    /// An `Error` at each hook point a reload or a restore reaches, while it cancels the coroutines of an edited
    /// coroutine function as the migration answers, with their waiters: a reload is rolled back, the coroutines
    /// as they were, and a restore cut short before it attached the state leaves the new VM empty, or unusable
    /// after; a usable VM then runs its coroutines to their ends.
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anErrorWhileAReloadOrARestoreCancelsCoroutinesLeavesAConsistentVm(boolean reload) {
        var engine = Engine.builder().metering(true).build();
        var total = countHooks(engine, reload);
        assertThat(total).isPositive();

        for (var reach = 1; reach <= total; reach++) {
            var fault = new FaultAt(reach);
            var vm = changeRun(engine, reload, fault);
            var context = (reload ? "reload" : "restore") + " with an Error at reach " + reach + " of " + total;
            assertThat(fault.thrown).as(context).isTrue();
            if (VmInvariants.failed(vm)) {
                assertThatThrownBy(() -> vm.advance(FRAME)).as(context).isInstanceOf(IllegalStateException.class);
                continue;
            }
            VmInvariants.check(vm);
            for (var tick = 0; tick < TICKS; tick++) {
                vm.advance(FRAME);
                VmInvariants.check(vm);
            }
            assertThat(liveCoroutines(vm)).as(context).isZero();
        }
    }

    /// A reload of a module whose list holds the handles of ended coroutines, beside a live one, edits their
    /// function: the ended handles stay ended, need no answer, and the live one ends as before; the state saves
    /// and restores the same.
    @Test
    void aReloadKeepsTheEndedHandlesOfAList() {
        var engine = Engine.create();
        var vm = engine.newVm(printed::add);
        vm.load(Source.of("m.script", HANDLES.formatted("")));
        vm.call("m", "fill");
        assertThat(vm.call("m", "ended")).isEqualTo(3);

        var report = vm.reload(List.of(Source.of("m.script", HANDLES.formatted("print(\"quick\");"))));

        assertThat(report).isEmpty();
        assertThat(vm.call("m", "ended")).isEqualTo(3);
        VmInvariants.check(vm);
        vm.advance(FRAME);
        assertThat(vm.call("m", "ended")).isEqualTo(4);
        VmInvariants.check(vm);
        var bytes = vm.save();
        var restored = engine.newVm(printed::add);
        restored.restore(
                SavedVm.parse(bytes),
                engine.compileAll(
                        List.of(Source.of("m.script", HANDLES.formatted("print(\"quick\");"))),
                        restored.definitions()));
        assertThat(restored.call("m", "ended")).isEqualTo(4);
        assertThat(restored.save()).isEqualTo(bytes);
        VmInvariants.check(restored);
    }

    /// Loads [#OLD_CODE] into a new VM of `engine`, ticks once, then reloads [#NEW_CODE] into it if `reload`, or
    /// restores its save into a new VM, under a migration that cancels the edited function's coroutines, with
    /// `fault` installed; returns the VM changed. Returns the number of hook points reached instead when `fault`
    /// throws at none.
    private Vm changeRun(Engine engine, boolean reload, FaultAt fault) {
        var vm = engine.newVm(printed::add);
        vm.load(Source.of("m.script", OLD_CODE));
        vm.advance(FRAME);
        Migration cancel = _ -> Resolution.cancel();
        var target = reload ? vm : engine.newVm(printed::add);
        var bytes = reload ? null : vm.save();
        var compiled =
                reload ? null : engine.compileAll(List.of(Source.of("m.script", NEW_CODE)), target.definitions());
        RuntimeHooks.install(fault);
        try {
            if (reload) {
                target.reload(List.of(Source.of("m.script", NEW_CODE)), cancel);
            } else {
                target.restore(SavedVm.parse(Objects.requireNonNull(bytes)), Objects.requireNonNull(compiled), cancel);
            }
        } catch (InjectedError _) {
            fault.thrown = true;
        } finally {
            RuntimeHooks.remove();
        }
        return target;
    }

    /// Returns the number of hook points a reload or a restore of [#changeRun] reaches without a fault.
    private int countHooks(Engine engine, boolean reload) {
        var counting = new FaultAt(0);
        changeRun(engine, reload, counting);
        return counting.reached;
    }

    /// Runs `action` on `vm`, inside a transaction if `inTransaction`; an [InjectedError] goes on.
    private static void run(Vm vm, String action, boolean inTransaction) {
        if (inTransaction) {
            vm.transaction(() -> run(vm, action, false));
            return;
        }
        switch (action) {
            case "stop" -> vm.call("m", "stop");
            case "tick" -> {
                vm.advance(FRAME);
                vm.advance(FRAME);
            }
            default -> vm.call("m", "begin");
        }
    }

    /// Advances `vm` by a tick, which an [InjectedError] may leave.
    private static void advance(Vm vm) {
        try {
            vm.advance(FRAME);
        } catch (InjectedError _) {
            // What the test injects; the VM repairs itself at its next host entry.
        }
    }

    private static int liveCoroutines(Vm vm) {
        return ApiAccess.factory().runtimeOf(vm).scheduler().liveCount();
    }

    /// Runs `action` with a hook that throws an [InjectedError] at the `reach`th time the thread reaches `point`,
    /// and, if `twice`, at the next time it reaches any of the coroutine hook points.
    private static void withErrors(String point, int reach, boolean twice, Runnable action) {
        new Injector(point, reach).during(twice, () -> {
            try {
                action.run();
            } catch (InjectedError _) {
                // What the test injects; the action handles what it expects of it.
            }
        });
    }

    /// A hook that throws an [InjectedError] at the `at`th hook point the thread reaches, whichever, and counts
    /// them.
    private static final class FaultAt implements RuntimeHooks.Hook {

        private final int at;
        private int reached;
        private boolean thrown;

        FaultAt(int at) {
            this.at = at;
        }

        @Override
        public void reached(String point) {
            if (++reached == at) {
                throw new InjectedError();
            }
        }
    }

    /// How many errors a case injects: one, a second at the next coroutine hook point reached, or those two and a
    /// third at the first coroutine hook point the next host entry reaches, its repair's if it repairs anything.
    enum Errors {
        ONCE,
        TWICE,
        IN_REPAIR
    }

    /// A hook that throws an [InjectedError] at the `reach`th time the thread reaches `point`, and when armed, at
    /// the next time it reaches any of the coroutine hook points.
    private static final class Injector {

        private final String point;
        private final int reach;
        private int reached;
        private boolean armed;
        private boolean armsAgain;

        Injector(String point, int reach) {
            this.point = point;
            this.reach = reach;
        }

        /// Arms it to throw at the next coroutine hook point reached.
        void armAtNextPoint() {
            armed = true;
        }

        /// Runs `action` with the hook installed, which arms itself once it threw at `point` if `twice`; returns
        /// whether an [InjectedError] left `action`, which it catches.
        boolean during(boolean twice, Runnable action) {
            armsAgain = twice;
            RuntimeHooks.install(this::reach);
            try {
                action.run();
                return false;
            } catch (InjectedError _) {
                return true;
            } finally {
                RuntimeHooks.remove();
            }
        }

        private void reach(String at) {
            if (armed && COROUTINE_POINTS.contains(at)) {
                armed = false;
                throw new InjectedError();
            }
            if (at.equals(point) && ++reached == reach) {
                armed = armsAgain;
                throw new InjectedError();
            }
        }
    }

    /// The JVM error a hook injects.
    private static final class InjectedError extends Error {

        private static final long serialVersionUID = 1L;
    }
}
