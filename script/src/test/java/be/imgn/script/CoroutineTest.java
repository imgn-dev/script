package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.runtime.VmInvariants;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/// Coroutines from the host's side (milestone 10 design 2, 3.1, 3.2, 7.2): `Vm.advance` and its ticks, what a
/// host cannot do with a coroutine function, the refusals of saves and reloads until coroutines are
/// recorded and journaled, the cap per starting module, and the frames in the VM size.
@Timeout(value = 30, unit = TimeUnit.SECONDS)
class CoroutineTest {

    /// The seconds of a tick of a 60 Hz game.
    private static final float FRAME = 1f / 60;

    private final List<String> printed = new ArrayList<>();

    @Test
    void aWaitForSecondsResumesAtTheFirstTickWhoseClockReachesItsDeadline() {
        var vm = newVm(Engine.builder().build());
        vm.load(Source.of("m.script", """
                coroutine fn delayed() {
                    print("start");
                    wait 0.5;
                    print("resumed");
                }
                start delayed();
                """));

        vm.advance(0.2f);
        vm.advance(0.2f);
        assertThat(printed).containsExactly("start");
        vm.advance(0.2f);

        assertThat(printed).containsExactly("start", "resumed");
        VmInvariants.check(vm);
    }

    @Test
    void aTickResumesTheReadyCoroutinesInStartOrderAndThoseStartedDuringItAtTheNextTick() {
        var vm = newVm(Engine.builder().build());
        vm.load(Source.of("m.script", """
                coroutine fn named(name: string) {
                    print("${name} starts");
                    wait next;
                    print("${name} resumes");
                }
                coroutine fn spawner() {
                    wait next;
                    start named("late");
                }
                start named("a");
                start spawner();
                start named("b");
                """));
        printed.clear();

        vm.advance(FRAME);
        assertThat(printed).containsExactly("a resumes", "late starts", "b resumes");
        vm.advance(FRAME);

        assertThat(printed).containsExactly("a resumes", "late starts", "b resumes", "late resumes");
        VmInvariants.check(vm);
    }

    @Test
    void aCoroutineThatCancelsItselfEndsAtItsNextSuspension() {
        var vm = newVm(Engine.builder().build());
        vm.load(Source.of("m.script", """
                var handles: List<Coroutine> = [];
                coroutine fn quitter() {
                    wait next;
                    handles[0].cancel();
                    print("still running");
                    wait next;
                    print("never");
                }
                handles.add(start quitter());
                export fn done() -> bool { return handles[0].done; }
                """));

        vm.advance(FRAME);
        vm.advance(FRAME);

        assertThat(printed).containsExactly("still running");
        assertThat(vm.call("m", "done")).isEqualTo(true);
        VmInvariants.check(vm);
    }

    @Test
    void advanceRefusesANegativeOrNonFiniteNumberOfSeconds() {
        var vm = newVm(Engine.builder().build());

        for (var seconds : new float[] {-1f, Float.NaN, Float.POSITIVE_INFINITY}) {
            assertThatThrownBy(() -> vm.advance(seconds))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("seconds must be finite and not negative, not " + seconds);
        }
        vm.advance(0);
    }

    @Test
    void aHostFunctionThatAdvancesDuringATickTrapsItsCoroutine() {
        var vm = newVm(Engine.builder().build());
        vm.defineFunction("reenter", Runnable.class, () -> vm.advance(FRAME));
        vm.load(Source.of("m.script", """
                coroutine fn reentering() {
                    wait next;
                    reenter();
                }
                start reentering();
                """));

        var trap = catchThrowableOfType(ScriptTrap.class, () -> vm.advance(FRAME));

        assertThat(trap.kind()).isEqualTo(TrapKind.JAVA_EXCEPTION);
        assertThat(trap.getCause()).isInstanceOf(IllegalStateException.class);
        assertThat(trap.getCause()).hasMessage("the VM cannot advance during a tick");
        VmInvariants.check(vm);
        vm.advance(FRAME);
    }

    @Test
    void theHostCannotCallACoroutineFunction() {
        var vm = newVm(Engine.builder().build());
        vm.load(Source.of("m.script", "export coroutine fn idle() { wait next; }"));

        assertThatThrownBy(() -> vm.call("m", "idle"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("function 'idle' is a coroutine: start it from script code");
        assertThatThrownBy(() -> vm.function("m", "idle", Runnable.class))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("function 'idle' is a coroutine: start it from script code");
    }

    @Test
    void aSavedLiveCoroutineGoesOnInTheRestoredVm() {
        var engine = Engine.builder().build();
        var vm = newVm(engine);
        var text = """
                coroutine fn count(first: i32) {
                    var n = first;
                    while n < first + 3 {
                        print(n);
                        n += 1;
                        wait next;
                    }
                }
                start count(10);
                """;
        vm.load(Source.of("m.script", text));
        vm.advance(FRAME);
        var bytes = vm.save();

        var restored = newVm(engine);
        restored.restore(
                SavedVm.parse(bytes), engine.compileAll(List.of(Source.of("m.script", text)), restored.definitions()));
        VmInvariants.check(restored);
        assertThat(restored.save()).isEqualTo(bytes);
        restored.advance(FRAME);
        restored.advance(FRAME);

        assertThat(printed).containsExactly("10", "11", "12");
        VmInvariants.check(restored);
    }

    @Test
    void aSavedHandleToACoroutineThatEndedStillSaysHowItEnded() {
        var engine = Engine.builder().build();
        var vm = newVm(engine);
        var text = """
                coroutine fn brief() {}
                let handle = start brief();
                export fn done() -> bool { return handle.done; }
                """;
        vm.load(Source.of("m.script", text));
        var bytes = vm.save();

        var restored = newVm(engine);
        restored.restore(
                SavedVm.parse(bytes), engine.compileAll(List.of(Source.of("m.script", text)), restored.definitions()));

        assertThat(restored.call("m", "done")).isEqualTo(true);
        assertThat(restored.save()).isEqualTo(bytes);
        VmInvariants.check(restored);
    }

    @Test
    void aReloadKeepsALiveCoroutineAndItsInitialiserMayStartOne() {
        var vm = newVm(Engine.builder().build());
        var text = """
                coroutine fn idle() { wait next; }
                export fn begin() { start idle(); }
                """;
        vm.load(Source.of("m.script", text));
        vm.call("m", "begin");

        vm.reload(List.of(Source.of("m.script", text + "let started = start idle();\n")));

        assertThat(ApiAccess.factory().runtimeOf(vm).scheduler().liveCoroutines())
                .hasSize(2);
        VmInvariants.checkAfterReload(vm);
        vm.advance(FRAME);
        VmInvariants.check(vm);
    }

    @Test
    void aReloadWithoutLiveCoroutinesRunsTheNewBodyOfACoroutineFunction() {
        var vm = newVm(Engine.builder().build());
        vm.load(Source.of("m.script", """
                coroutine fn greet() { wait next; print("old"); }
                export fn begin() { start greet(); }
                """));
        vm.call("m", "begin");
        vm.advance(FRAME);

        vm.reload(List.of(Source.of("m.script", """
                coroutine fn greet() { print("new"); wait next; print("newer"); }
                export fn begin() { start greet(); }
                """)));
        vm.call("m", "begin");
        vm.advance(FRAME);

        assertThat(printed).containsExactly("old", "new", "newer");
        VmInvariants.check(vm);
    }

    /// A failed installation cancels the coroutines its module started, whatever module defines their function,
    /// and those of the functions it retired.
    @Test
    void aFailedInstallationCancelsItsCoroutines() {
        var vm = newVm(Engine.builder().build());
        vm.load(Source.of("lib.script", "export coroutine fn idle() { wait 1000.0; }"));

        assertThatThrownBy(() -> vm.load(Source.of("m.script", """
                        import lib;
                        coroutine fn mine() { wait next; print("resumed"); }
                        start mine();
                        start lib.idle();
                        let zero = 0;
                        let broken = 1 / zero;
                        """))).isInstanceOf(ScriptTrap.class);

        VmInvariants.check(vm);
        assertThat(ApiAccess.factory().runtimeOf(vm).scheduler().liveCount()).isZero();
        vm.advance(FRAME);
        assertThat(printed).isEmpty();
        vm.load(Source.of("m.script", """
                coroutine fn mine() { print("mine"); }
                start mine();
                """));
        assertThat(printed).containsExactly("mine");
        VmInvariants.check(vm);
    }

    /// The cap counts the coroutines of the module whose code runs `start`, whatever module declares the function.
    @Test
    void theCapCountsTheCoroutinesOfTheStartingModule() {
        var vm = newVm(Metering.METERED.builder().build());
        vm.setLimits(ResourceLimits.NONE.withMaxCoroutines(1));
        vm.load(Source.of("a.script", """
                export coroutine fn idle() { wait 1000.0; }
                start idle();
                """));
        vm.load(Source.of("b.script", """
                import a;
                export fn begin() { start a.idle(); }
                """));

        vm.call("b", "begin");
        var trap = catchThrowableOfType(ScriptTrap.class, () -> vm.call("b", "begin"));

        assertThat(trap.kind()).isEqualTo(TrapKind.TOO_MANY_COROUTINES);
        assertThat(trap.getMessage()).isEqualTo("too many coroutines (limit 1)");
        vm.setLimits(ResourceLimits.NONE.withMaxCoroutines(2));
        vm.call("b", "begin");
        assertThatThrownBy(() -> vm.setLimits(ResourceLimits.NONE.withMaxCoroutines(1)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("module 'b' started 2 live coroutines, more than maxCoroutines 1");
        VmInvariants.check(vm);
    }

    /// A live coroutine adds its frame to the VM size: 96 bytes and its slots, 4 for an `i32`, given back when it
    /// ends.
    @Test
    void aLiveCoroutineAddsItsFrameToTheVmSize() {
        var vm = newVm(Metering.METERED.builder().build());
        vm.setLimits(ResourceLimits.NONE);
        vm.load(Source.of("m.script", """
                coroutine fn counting(n: i32) { wait next; }
                export fn begin() { start counting(1); }
                """));
        var before = vm.size();

        vm.call("m", "begin");
        assertThat(vm.size()).isEqualTo(before + 100);
        VmInvariants.check(vm);
        vm.advance(FRAME);

        assertThat(vm.size()).isEqualTo(before);
        VmInvariants.check(vm);
    }

    private Vm newVm(Engine engine) {
        return engine.newVm(printed::add);
    }
}
