package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import be.imgn.script.EventsFixtures.HitRaiser;
import be.imgn.script.EventsFixtures.MoveRaiser;
import be.imgn.script.EventsFixtures.ResultTick;
import be.imgn.script.EventsFixtures.Shaky;
import be.imgn.script.EventsFixtures.Target;
import be.imgn.script.EventsFixtures.TickRaiser;
import be.imgn.script.EventsFixtures.WrongTick;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.runtime.VmInvariants;
import be.imgn.script.internal.runtime.support.Meter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.EnumSource;

/// Events (milestone 6 design 9): declared by the engine, handled by declared handlers, raised by scripts and
/// by the host, and dispatched by module, then in declaration order, under the trap policy of the host's
/// listener.
@ParameterizedClass
@EnumSource(Metering.class)
class EventsTest {

    private final Metering metering;

    private final List<String> printed = new ArrayList<>();
    private final Engine engine;
    private final Vm vm;

    EventsTest(Metering metering) {
        this.metering = metering;
        engine = metering.builder()
                .declareClass(Target.class)
                .mapRecord(Shaky.class, "vec3")
                .declareEvent("hit", ScriptType.of(Target.class), ScriptType.I32)
                .declareEvent("tick", ScriptType.F32)
                .declareEvent("player.moved", ScriptType.of(Shaky.class))
                .build();
        vm = engine.newVm(printed::add);
    }

    @Test
    void handlersRunByModuleInInstallationOrderThenInDeclarationOrder() {
        vm.load(Source.of("b.script", """
                on tick(dt) { print("b1 ${dt}"); }
                on hit(target, damage) { print("b hit"); }
                on tick(dt) { print("b2 ${dt}"); }
                """));
        vm.load(Source.of("a.script", "on tick(dt) { print(\"a1 ${dt}\"); }"));

        vm.raise("tick", 0.5f);
        vm.event("tick", TickRaiser.class).raise(1.5f);

        assertThat(printed).containsExactly("b1 0.5", "b2 0.5", "a1 0.5", "b1 1.5", "b2 1.5", "a1 1.5");
        VmInvariants.check(vm);
    }

    @Test
    void modulesLoadedTogetherRunTheirHandlersInTheOrderTheyAreInstalled() {
        vm.loadAll(List.of(
                Source.of("top.script", "import base;\non tick(dt) { print(\"top\"); }"),
                Source.of("base.script", "on tick(dt) { print(\"base\"); }")));

        vm.raise("tick", 1f);

        assertThat(printed).containsExactly("base", "top");
    }

    @Test
    void aModuleWhoseInstallationFailsRegistersNoHandler() {
        var failure = catchThrowableOfType(ScriptTrap.class, () -> vm.load(Source.of("broken.script", """
                on tick(dt) { print("never"); }
                let zero = 0;
                print(1 / zero);
                """)));
        vm.load(Source.of("kept.script", "on tick(dt) { print(\"kept\"); }"));

        vm.raise("tick", 1f);

        assertThat(failure.kind()).isEqualTo(TrapKind.INTEGER_DIVISION_BY_ZERO);
        assertThat(printed).containsExactly("kept");
        VmInvariants.check(vm);
    }

    /// A subscription runs for the host's raises too, after the module's declared handlers; the registry holds
    /// its value, whose capture shares a list with a module variable, until it is cancelled, and a cancelled
    /// handle kept in a module variable holds nothing (design 9.3, F9).
    @Test
    void aSubscriptionHoldsItsValueUntilItIsCancelled() {
        vm.load(Source.of("game.script", """
                var shared = [1, 2, 3];
                fn reporter(items: List<i32>) -> fn(f32) {
                    return fn(dt) => print("subscribed ${items.length}");
                }
                var handle = events.tick.subscribe(reporter(shared));
                on tick(dt) { print("declared"); }
                export fn stop() { handle.cancel(); }
                export fn stopAgain() { handle.cancel(); }
                """));
        VmInvariants.check(vm);

        vm.raise("tick", 1f);
        VmInvariants.check(vm);
        vm.call("game", "stop");
        VmInvariants.check(vm);
        vm.raise("tick", 1f);
        vm.call("game", "stopAgain");

        assertThat(printed).containsExactly("declared", "subscribed 3", "declared");
        VmInvariants.check(vm);
    }

    /// A counted subscription's call is protected while it runs and unwound once it ends (design 9.5 steps 2
    /// and 5), whether it returns or traps; its capture shares a list with a module variable, so that a count
    /// left too high is seen.
    @Test
    void aCountedSubscriptionIsUnwoundWhetherItReturnsOrTraps() {
        var trapped = new ArrayList<String>();
        vm.setEventTrapListener((path, trap) -> trapped.add(path + ": " + trap.getMessage()));
        vm.load(Source.of("game.script", """
                var shared = [1, 2, 3];
                fn reporter(items: List<i32>) -> fn(f32) {
                    return fn(dt) => print("${items[i32(dt)]}");
                }
                let handle = events.tick.subscribe(reporter(shared));
                export fn stop() { handle.cancel(); }
                """));

        vm.raise("tick", 1f);
        VmInvariants.check(vm);
        vm.raise("tick", 5f);
        VmInvariants.check(vm);
        vm.event("tick", TickRaiser.class).raise(2f);
        VmInvariants.check(vm);
        vm.call("game", "stop");

        assertThat(printed).containsExactly("2", "3");
        assertThat(trapped).containsExactly("tick: index out of bounds");
        VmInvariants.check(vm);
    }

    /// A handler that cancels its own subscription runs to its end: the dispatch's protection keeps its value,
    /// released once the call ends (design 9.5, F9).
    @Test
    void aHandlerThatCancelsItsOwnSubscriptionKeepsItsCapturesUntilItEnds() {
        vm.load(Source.of("game.script", """
                var shared = [1, 2, 3];
                var handle: Option<Subscription> = None;
                fn reporter(items: List<i32>) -> fn(f32) {
                    return fn(dt) {
                        if let Some(s) = handle {
                            s.cancel();
                        }
                        print("${items}");
                    };
                }
                handle = Some(events.tick.subscribe(reporter(shared)));
                """));

        vm.raise("tick", 1f);
        VmInvariants.check(vm);
        vm.raise("tick", 1f);

        assertThat(printed).containsExactly("[1, 2, 3]");
        VmInvariants.check(vm);
    }

    /// A module whose initialiser hands a lambda to another module, which subscribes it, then traps: the entry
    /// is cancelled with the failed installation, though the other module owns it, and its value released, so
    /// the list its capture shares with the other module is held once again (design 2.5 rule 3).
    @Test
    void aFailedInstallationCancelsTheSubscriptionsOfItsFunctions() {
        vm.load(Source.of("registry.script", """
                export var shared = [1, 2, 3];
                export fn register(f: fn(f32)) {
                    events.tick.subscribe(f);
                }
                on tick(dt) { print("registry"); }
                """));
        var failure = catchThrowableOfType(ScriptTrap.class, () -> vm.load(Source.of("broken.script", """
                import registry;
                fn reporter(items: List<i32>) -> fn(f32) {
                    return fn(dt) => print("broken ${items.length}");
                }
                registry.register(reporter(registry.shared));
                events.tick.raise(1.0);
                let zero = 0;
                print(1 / zero);
                """)));

        vm.raise("tick", 1f);

        assertThat(failure.kind()).isEqualTo(TrapKind.INTEGER_DIVISION_BY_ZERO);
        assertThat(printed).containsExactly("registry", "broken 3", "registry");
        VmInvariants.check(vm);
    }

    @Test
    void withoutAListenerEveryHandlerRunsThenTheFirstTrapLeavesWithTheLaterOnesSuppressed() {
        vm.load(Source.of("game.script", """
                on tick(dt) { print("first"); }
                on tick(dt) {
                    print(10 / (i32(dt) - 1));
                }
                on tick(dt) { print("third"); }
                on tick(dt) {
                    let items = [1];
                    print(items[i32(dt)]);
                }
                on tick(dt) { print("fifth"); }
                """));

        var trap = catchThrowableOfType(ScriptTrap.class, () -> vm.raise("tick", 1f));

        assertThat(printed).containsExactly("first", "third", "fifth");
        assertThat(trap.kind()).isEqualTo(TrapKind.INTEGER_DIVISION_BY_ZERO);
        assertThat(trap.scriptStackTrace().getFirst())
                .isEqualTo(new ScriptStackFrame("game", "game.script", "on tick", 3));
        assertThat(trap.getSuppressed()).singleElement().isInstanceOfSatisfying(ScriptTrap.class, suppressed -> {
            assertThat(suppressed.kind()).isEqualTo(TrapKind.INDEX_OUT_OF_BOUNDS);
            assertThat(suppressed.scriptStackTrace().getFirst().line()).isEqualTo(8);
        });
        VmInvariants.check(vm);
    }

    @Test
    void aListenerThatReturnsReceivesEachTrapAndTheDispatchGoesOn() {
        var trapped = new ArrayList<String>();
        vm.setEventTrapListener((path, trap) -> trapped.add(path + ": " + trap.getMessage()));
        vm.load(Source.of("game.script", """
                on player.moved(at) { print(10 / i32(at.x)); }
                on player.moved(at) { print("second"); }
                """));

        vm.raise("player.moved", new Shaky(0, 1, 2));
        vm.load(Source.of("raiser.script", "events.player.moved.raise(vec3(0.0, 1.0, 2.0));"));

        assertThat(trapped)
                .containsExactly("player.moved: integer division by zero", "player.moved: integer division by zero");
        assertThat(printed).containsExactly("second", "second");
        VmInvariants.check(vm);
    }

    @Test
    void aListenerThatThrowsStopsTheDispatchAndItsExceptionLeavesAHostRaiseUnchanged() {
        var stop = new IllegalStateException("stop");
        vm.setEventTrapListener((_, _) -> {
            throw stop;
        });
        vm.load(Source.of("game.script", """
                on tick(dt) { print(10 / i32(dt)); }
                on tick(dt) { print("never"); }
                """));

        assertThatThrownBy(() -> vm.raise("tick", 0f)).isSameAs(stop);
        assertThatThrownBy(() -> vm.event("tick", TickRaiser.class).raise(0f)).isSameAs(stop);
        assertThat(printed).isEmpty();
        VmInvariants.check(vm);
    }

    @Test
    void aListenerExceptionLeavesAScriptRaiseAsAJavaExceptionTrapAtTheRaise() {
        var stop = new IllegalStateException("stop");
        vm.setEventTrapListener((_, _) -> {
            throw stop;
        });
        vm.load(Source.of("game.script", """
                on tick(dt) { print(10 / i32(dt)); }
                on tick(dt) { print("never"); }
                """));

        var trap = catchThrowableOfType(
                ScriptTrap.class, () -> vm.load(Source.of("raiser.script", "let x = 1;\nevents.tick.raise(0.0);")));

        assertThat(trap.kind()).isEqualTo(TrapKind.JAVA_EXCEPTION);
        assertThat(trap).hasCause(stop);
        assertThat(trap.scriptStackTrace().getFirst())
                .isEqualTo(new ScriptStackFrame("raiser", "raiser.script", "<module initialiser>", 2));
        assertThat(printed).isEmpty();
        VmInvariants.check(vm);
    }

    @Test
    void aListenerThatRethrowsATrapLeavesAScriptRaiseWithThatTrap() {
        vm.setEventTrapListener((_, trap) -> {
            throw trap;
        });
        vm.load(Source.of("game.script", """
                on tick(dt) { print(10 / i32(dt)); }
                on tick(dt) { print("never"); }
                """));

        var trap = catchThrowableOfType(
                ScriptTrap.class, () -> vm.load(Source.of("raiser.script", "events.tick.raise(0.0);")));

        assertThat(trap.kind()).isEqualTo(TrapKind.INTEGER_DIVISION_BY_ZERO);
        assertThat(trap.scriptStackTrace())
                .extracting(ScriptStackFrame::functionName)
                .containsExactly("on tick", "<module initialiser>");
        assertThat(printed).isEmpty();
    }

    /// A handler whose scoped call traps (milestone 6 design 3.3): the dispatcher unwinds the lambda's arena
    /// entry with the pin stack, so that the next handler's scoped call works, and the arena and the pin stack
    /// are empty after the raise.
    @Test
    void aHandlerWhoseScopedCallTrapsLeavesTheNextHandlersScopedCallWorking() {
        var trapped = new ArrayList<String>();
        vm.setEventTrapListener((path, trap) -> trapped.add(path + ": " + trap.getMessage()));
        vm.load(Source.of("game.script", """
                fn apply(f: fn(i32) -> i32, x: i32) -> i32 {
                    return f(x);
                }
                on tick(dt) {
                    let items = [1, 2];
                    print("${apply(fn(x) => x / (i32(dt) - 1) + items.length, 1)}");
                }
                on tick(dt) {
                    let items = [1, 2, 3];
                    print("${apply(fn(x) => x + items.length, i32(dt))}");
                }
                """));

        vm.raise("tick", 1f);
        VmInvariants.check(vm);
        vm.raise("tick", 2f);

        assertThat(trapped).containsExactly("tick: integer division by zero");
        assertThat(printed).containsExactly("4", "3", "5");
        VmInvariants.check(vm);
    }

    /// A JVM `Error` in a handler ends the dispatch and the host's call, as anywhere else (milestone 6 design
    /// 9.5): the later handlers do not run, and the counts it leaves are never too low; the next raise works.
    @Test
    void aJvmErrorInAHandlerEndsTheDispatchAndTheHostsCall() {
        var error = new InternalError("broken host");
        var failing = new ArrayList<Boolean>(List.of(true));
        vm.defineFunction("host.fail", Runnable.class, () -> {
            if (failing.getFirst()) {
                throw error;
            }
        });
        vm.setEventTrapListener((_, _) -> printed.add("listener"));
        vm.load(Source.of("game.script", """
                var kept = [1, 2];
                on tick(dt) {
                    for var item in kept {
                        item += 1;
                        host.fail();
                    }
                }
                on tick(dt) { print("second"); }
                """));

        assertThatThrownBy(() -> vm.raise("tick", 1f)).isSameAs(error);
        assertThat(printed).isEmpty();
        VmInvariants.check(vm);
        failing.set(0, false);
        vm.raise("tick", 1f);

        assertThat(printed).containsExactly("second");
        VmInvariants.check(vm);
    }

    @Test
    void aHandlerThatRaisesAnEventRunsTheNestedDispatchToItsEnd() {
        vm.load(Source.of("game.script", """
                on tick(dt) {
                    print("tick ${dt}");
                    if dt < 2.0 {
                        events.tick.raise(dt + 1.0);
                    }
                    print("tick ${dt} done");
                }
                on tick(dt) { print("second ${dt}"); }
                """));

        vm.raise("tick", 1f);

        assertThat(printed)
                .containsExactly("tick 1.0", "tick 2.0", "tick 2.0 done", "second 2.0", "tick 1.0 done", "second 1.0");
    }

    @Test
    void aHandlerThatRaisesItsOwnEventWithoutEndTrapsWithTheCallDepth() {
        vm.load(Source.of("game.script", "on tick(dt) { events.tick.raise(dt); }"));

        var trap = catchThrowableOfType(ScriptTrap.class, () -> vm.raise("tick", 1f));

        assertThat(trap.kind()).isEqualTo(TrapKind.CALL_DEPTH_EXCEEDED);
        VmInvariants.check(vm);
        vm.load(Source.of("after.script", "print(\"after\");"));
        assertThat(printed).containsExactly("after");
    }

    /// A stack overflow is an `Error`, not a handler trap (milestone 6 design 9.5): a handler that raises its
    /// own event without end leaves the host's raise as `call depth exceeded` even with a listener, which
    /// receives nothing, and the counts the frames it crossed leave are recounted by the next host entry. A metered
    /// engine counts the depth (milestone 8 design 5): the innermost dispatch traps before it begins, an ordinary
    /// trap of the handler that raised, which the listener receives once; every outer handler then goes on.
    @Test
    void aRunawayRecursionIsNotAHandlerTrapEvenWithAListener() {
        var trapped = new ArrayList<TrapKind>();
        vm.setEventTrapListener((_, trap) -> trapped.add(trap.kind()));
        vm.load(Source.of("game.script", """
                var kept = [1, 2];
                on tick(dt) {
                    let held = kept;
                    events.tick.raise(dt);
                    print("${held.length}");
                }
                """));

        if (metering == Metering.METERED) {
            vm.raise("tick", 1f);

            assertThat(trapped).containsExactly(TrapKind.CALL_DEPTH_EXCEEDED);
            assertThat(printed).isNotEmpty().allMatch("2"::equals);
            printed.clear();
        } else {
            var trap = catchThrowableOfType(ScriptTrap.class, () -> vm.raise("tick", 1f));

            assertThat(trap.kind()).isEqualTo(TrapKind.CALL_DEPTH_EXCEEDED);
            assertThat(trapped).isEmpty();
            assertThat(printed).isEmpty();
        }
        VmInvariants.check(vm);
        vm.load(Source.of("after.script", "print(\"after\");"));
        assertThat(printed).containsExactly("after");
        VmInvariants.check(vm);
    }

    /// A handler whose own recursion overflows the stack ends the dispatch and the raise with `call depth
    /// exceeded` (milestone 6 design 9.5): the listener is not called, and neither are the later handlers, of
    /// its module or of another. A metered engine traps on the counted depth first, an ordinary trap.
    @Test
    void aStackOverflowInAHandlerEndsTheDispatchWithoutTheListener() {
        var trapped = new ArrayList<TrapKind>();
        vm.setEventTrapListener((_, trap) -> trapped.add(trap.kind()));
        vm.load(Source.of("deep.script", """
                fn descend(n: i32) -> i32 { return descend(n + 1) + 1; }
                on tick(dt) { print("first"); }
                on tick(dt) { print("${descend(0)}"); }
                on tick(dt) { print("third"); }
                """));
        vm.load(Source.of("later.script", "on tick(dt) { print(\"later\"); }"));

        if (metering == Metering.METERED) {
            // A metered engine counts the depth, so the handler's trap is an ordinary one: the listener receives it,
            // and the dispatch goes on from the depth it found (milestone 8 design ED7), so the later handlers run.
            vm.raise("tick", 1f);

            assertThat(trapped).containsExactly(TrapKind.CALL_DEPTH_EXCEEDED);
            assertThat(printed).containsExactly("first", "third", "later");
        } else {
            var trap = catchThrowableOfType(ScriptTrap.class, () -> vm.raise("tick", 1f));

            assertThat(trap.kind()).isEqualTo(TrapKind.CALL_DEPTH_EXCEEDED);
            assertThat(trapped).isEmpty();
            assertThat(printed).containsExactly("first");
        }
        VmInvariants.check(vm);
        printed.clear();
        vm.load(Source.of("after.script", "print(\"after\");"));
        assertThat(printed).containsExactly("after");
    }

    /// A handler that traps deep in a metered engine leaves the depth where the dispatch found it (milestone 8
    /// design ED7): the next handler recurses exactly as deep before it traps in turn, and the last one runs.
    @Test
    void aHandlerTrappingDeepLeavesTheDepthWhereTheDispatchFoundIt() {
        assumeTrue(metering == Metering.METERED, "only a metered engine counts the depth");
        var trapped = new ArrayList<TrapKind>();
        vm.setEventTrapListener((_, trap) -> trapped.add(trap.kind()));
        vm.load(Source.of("deep.script", """
                var depths: List<i32> = [];
                var n = 0;
                fn descend() -> i32 { n += 1; return descend() + 1; }
                on tick(dt) { n = 0; descend(); }
                on tick(dt) { depths.add(n); n = 0; descend(); }
                on tick(dt) { depths.add(n); print("${depths[0] == depths[1]} ${depths[0] > 50}"); }
                """));

        vm.raise("tick", 1f);

        assertThat(trapped).containsExactly(TrapKind.CALL_DEPTH_EXCEEDED, TrapKind.CALL_DEPTH_EXCEEDED);
        assertThat(printed).containsExactly("true true");
        VmInvariants.check(vm);
    }

    /// A recursive script raise 6 levels deep whose innermost handler traps: the trap leaves each level as its
    /// dispatch's first trap, charged 8,192 steps by the innermost dispatch only, and counted once; the same
    /// with an innermost handler calling a disabled module, a trap charged once and counted never (P2-B1).
    @Test
    void aTrapLeavingARecursiveRaiseIsChargedOnce() {
        assumeTrue(metering == Metering.METERED, "only a metered engine charges a trap");
        vm.load(Source.of("lib.script", "export fn answer() -> i32 { return 42; }"));
        vm.load(Source.of("deep.script", """
                import lib;
                var disabled = false;
                on tick(dt) {
                    if dt < 6.0 {
                        events.tick.raise(dt + 1.0);
                    } else if disabled {
                        print(lib.answer());
                    } else {
                        print(1 / 0);
                    }
                }
                export fn go(viaDisabled: bool) {
                    disabled = viaDisabled;
                    events.tick.raise(1.0);
                }
                """));

        var trap = catchThrowableOfType(ScriptTrap.class, () -> vm.call("deep", "go", false));

        assertThat(trap.kind()).isEqualTo(TrapKind.INTEGER_DIVISION_BY_ZERO);
        assertThat(stepsSpent() / Meter.TRAP_STEPS).isEqualTo(1);
        assertThat(vm.faultCount("deep")).isEqualTo(1);

        vm.disableModule("lib");
        var disabled = catchThrowableOfType(ScriptTrap.class, () -> vm.call("deep", "go", true));

        assertThat(disabled.kind()).isEqualTo(TrapKind.MODULE_DISABLED);
        assertThat(stepsSpent() / Meter.TRAP_STEPS).isEqualTo(1);
        assertThat(vm.faultCount("deep")).isEqualTo(1);
        VmInvariants.check(vm);
    }

    /// Returns the steps the last call into the VM spent.
    private long stepsSpent() {
        var meter = Objects.requireNonNull(ApiAccess.factory().runtimeOf(vm).meter());
        return ResourceLimits.UNLIMITED - meter.stepsLeft();
    }

    /// A dispatch whose own units of depth pass the call depth traps before it begins, leaving no record on the
    /// dispatch stack (milestone 8 design ED2): the host entry's 12 units fit a limit of 17, its 10 more do not.
    /// Under the default, the same raise runs its handler.
    @Test
    void aDispatchThatTrapsOnItsOwnDepthLeavesNoRecord() {
        assumeTrue(metering == Metering.METERED, "only a metered engine counts the depth");
        vm.load(Source.of("game.script", "on tick(dt) { print(\"never\"); }"));
        vm.setLimits(ResourceLimits.DEFAULT.withCallDepth(17));

        var trap = catchThrowableOfType(ScriptTrap.class, () -> vm.raise("tick", 1f));

        assertThat(trap.getMessage()).isEqualTo("call depth exceeded (limit 17 units)");
        assertThat(printed).isEmpty();
        VmInvariants.check(vm);
        vm.setLimits(ResourceLimits.DEFAULT);
        vm.raise("tick", 1f);
        assertThat(printed).containsExactly("never");
    }

    /// Every way a dispatch ends abnormally pops its record (milestone 8 design ED2): a listener that throws, and a
    /// nested dispatch whose handler traps without a listener, which traps the outer handler in turn.
    @Test
    void aDispatchEndingAbnormallyLeavesTheDispatchStackBalanced() {
        vm.load(Source.of("game.script", """
                on tick(dt) { events.player.moved.raise(vec3(dt, 0.0, 0.0)); }
                on player.moved(position) { let zero = 0; print("${1 / zero}"); }
                """));

        var nested = catchThrowableOfType(ScriptTrap.class, () -> vm.raise("tick", 1f));
        VmInvariants.check(vm);
        vm.setEventTrapListener((_, trap) -> {
            throw new IllegalStateException("the listener refuses " + trap.kind());
        });
        var refused = catchThrowableOfType(IllegalStateException.class, () -> vm.raise("tick", 1f));

        assertThat(nested.kind()).isEqualTo(TrapKind.INTEGER_DIVISION_BY_ZERO);
        // The listener refuses the inner trap first; the script raise maps that refusal to a trap of the outer
        // handler, which the listener refuses in turn, out of the host's raise.
        assertThat(refused).hasMessage("the listener refuses JAVA_EXCEPTION");
        VmInvariants.check(vm);
        vm.setEventTrapListener(null);
        vm.load(Source.of("after.script", "print(\"after\");"));
        assertThat(printed).containsExactly("after");
    }

    /// The listener receives a trap once the handler's frames are unwound (milestone 6 design 9.5 step 4): a
    /// list the handler's `for var` pinned is free again, so code the listener calls may change it.
    @Test
    void theListenerRunsAfterTheTrappedHandlersPinsAreUndone() {
        vm.setEventTrapListener((path, trap) -> {
            printed.add(path + ": " + trap.getMessage());
            vm.call("game", "grow");
        });
        vm.load(Source.of("game.script", """
                var items = [1, 2];
                export fn grow() { items.add(items.length + 1); }
                export fn count() -> i32 { return items.length; }
                on tick(dt) {
                    for var item in items {
                        item += 1 / (item - 2);
                    }
                }
                """));

        vm.raise("tick", 1f);

        assertThat(printed).containsExactly("tick: integer division by zero");
        assertThat(vm.call("game", "count")).isEqualTo(3);
        VmInvariants.check(vm);
    }

    @Test
    void aModuleInstalledDuringADispatchHandlesTheNextRaise() {
        var installed = new ArrayList<CompiledModule>();
        vm.defineFunction("install", Runnable.class, () -> {
            if (installed.isEmpty()) {
                installed.add(vm.load(Source.of("late.script", "on tick(dt) { print(\"late ${dt}\"); }")));
            }
        });
        vm.load(Source.of("game.script", "on tick(dt) {\n    install();\n    print(\"early ${dt}\");\n}"));

        vm.raise("tick", 1f);
        vm.raise("tick", 2f);

        assertThat(printed).containsExactly("early 1.0", "early 2.0", "late 2.0");
        VmInvariants.check(vm);
    }

    @Test
    void anEventRaisedFromJavaCodeAScriptCalledIsANestedHostEntry() {
        var tick = vm.event("tick", TickRaiser.class);
        vm.defineFunction("relay", Runnable.class, () -> tick.raise(3f));
        vm.load(Source.of("game.script", """
                on tick(dt) { print("tick ${dt}"); }
                export fn run() {
                    var items = [1, 2];
                    for var item in items {
                        relay();
                        item += 1;
                    }
                    print("${items}");
                }
                """));

        vm.call("game", "run");

        assertThat(printed).containsExactly("tick 3.0", "tick 3.0", "[2, 3]");
        VmInvariants.check(vm);
    }

    @Test
    void scriptsAndTheHostRaiseEventsOfDeclaredClassesAndRecords() {
        var target = new Target("orc");
        vm.load(Source.of("game.script", """
                on hit(target, damage) {
                    target.damage(damage);
                    print("${target.name()} ${target.hp()}");
                }
                on player.moved(at) { print("${at.x + at.y + at.z}"); }
                export fn strike(target: Target) {
                    events.hit.raise(target, 2);
                    events.player.moved.raise(vec3(1.0, 2.0, 3.0));
                }
                """));

        vm.call("game", "strike", target);
        vm.event("hit", HitRaiser.class).raise(target, 3);
        vm.raise("hit", target, 1);
        vm.event("player.moved", MoveRaiser.class).raise(new Shaky(1, 1, 1));
        vm.raise("player.moved", new Shaky(2, 2, 2));

        assertThat(printed).containsExactly("orc 8", "6.0", "orc 5", "orc 4", "3.0", "6.0");
        VmInvariants.check(vm);
    }

    @Test
    void aRecordWhoseAccessorThrowsReachesTheHostUnchangedAndNoHandlerRuns() {
        vm.load(Source.of("game.script", "on player.moved(at) { print(\"moved\"); }"));
        var shaky = new Shaky(1, 2, Shaky.BREAKING_Z);

        assertThatThrownBy(() -> vm.event("player.moved", MoveRaiser.class).raise(shaky))
                .isExactlyInstanceOf(UnsupportedOperationException.class)
                .hasMessage("y of a shaky record");
        assertThatThrownBy(() -> vm.raise("player.moved", shaky))
                .isExactlyInstanceOf(UnsupportedOperationException.class);
        assertThat(printed).isEmpty();
        VmInvariants.check(vm);
    }

    @Test
    void anEventInterfaceMustTakeTheEventsJavaTypesAndReturnNothing() {
        assertThatThrownBy(() -> vm.event("tick", WrongTick.class))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("cannot raise event 'tick' through " + WrongTick.class.getName()
                        + ": its method raise is (int)void, and it must be (float)void");
        assertThatThrownBy(() -> vm.event("tick", ResultTick.class))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("its method raise is (float)int");
        assertThatThrownBy(() -> vm.event("hit", TickRaiser.class)).isExactlyInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> vm.event("player", TickRaiser.class))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("no event named 'player' is declared");
        assertThatThrownBy(() -> vm.event("tick", Runnable.class)).isExactlyInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @SuppressWarnings("NullAway")
    void anEventInterfaceRefusesANullReferenceBeforeAnyHandlerRuns() {
        vm.load(Source.of("game.script", "on hit(target, damage) { print(\"hit\"); }"));
        var hit = vm.event("hit", HitRaiser.class);
        var move = vm.event("player.moved", MoveRaiser.class);

        assertThatThrownBy(() -> hit.raise(null, 1))
                .isExactlyInstanceOf(NullPointerException.class)
                .hasMessage("argument 1 of event 'hit' is null, but its type 'Target' is not nullable");
        assertThatThrownBy(() -> move.raise(null))
                .isExactlyInstanceOf(NullPointerException.class)
                .hasMessage("argument 1 of event 'player.moved' is null, but its type 'vec3' is not nullable");
        assertThat(printed).isEmpty();
    }

    @Test
    void aBoxedRaiseChecksItsArguments() {
        vm.load(Source.of("game.script", "on hit(target, damage) { print(\"hit\"); }"));

        assertThatThrownBy(() -> vm.raise("hit", new Target("orc")))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("event 'hit' takes 2 arguments, not 1");
        assertThatThrownBy(() -> vm.raise("tick"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("event 'tick' takes 1 argument, not 0");
        assertThatThrownBy(() -> vm.raise("hit", new Target("orc"), 1f))
                .isExactlyInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> vm.raise("hit", null, 1)).isExactlyInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> vm.raise("player.moved", "here")).isExactlyInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> vm.raise("missing", 1))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("no event named 'missing' is declared");
        assertThat(printed).isEmpty();
    }

    @Test
    void theFramesOfAHandlerAndOfItsLambdasNameTheEvent() {
        vm.load(Source.of("game.script", """
                on player.moved(at) {
                    let divide = fn(n: i32) => n / i32(at.x);
                    print(divide(1));
                }
                """));

        var trap = catchThrowableOfType(ScriptTrap.class, () -> vm.raise("player.moved", new Shaky(0, 0, 0)));

        assertThat(trap.scriptStackTrace())
                .extracting(ScriptStackFrame::functionName)
                .containsExactly("on player.moved.<lambda>", "on player.moved");
    }

    @Test
    void anEventsPathDoesNotConflictWithAGlobalOfTheSamePath() {
        vm.defineFunction("tick", Runnable.class, () -> printed.add("function"));
        vm.load(Source.of("game.script", "on tick(dt) { print(\"event\"); }\ntick();\nevents.tick.raise(1.0);"));
        vm.raise("tick", 1f);

        assertThat(printed).containsExactly("function", "event");
    }

    /// The parameters of an event take at most 252 slots (plan amendment 93): a handler receives them all, and
    /// scripts and the host raise the event, the host through an interface and boxed.
    @Test
    void anEventTakesAtMost252ParameterSlots() {
        var types = Collections.nCopies(252, ScriptType.I32).toArray(ScriptType[]::new);
        var wide = metering.builder().declareEvent("wide", types).build().newVm(printed::add);
        var parameters = IntStream.range(0, 252).mapToObj(i -> "p" + i).collect(Collectors.joining(", "));
        wide.load(Source.of("wide.script", "on wide(" + parameters + ") { print(p0 + p126 + p251); }"));
        var arguments = IntStream.range(0, 252).mapToObj(Integer::toString).collect(Collectors.joining(", "));
        wide.load(Source.of("raiser.script", "events.wide.raise(" + arguments + ");"));

        wide.raise(
                "wide", IntStream.range(0, 252).mapToObj(i -> (Object) (i * 2)).toArray());

        assertThat(printed).containsExactly("377", "754");
        var tooWide = Collections.nCopies(253, ScriptType.I32).toArray(ScriptType[]::new);
        assertThatThrownBy(
                        () -> metering.builder().declareEvent("wide", tooWide).build())
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("event 'wide' needs 253 parameter slots, the limit is 252");
    }

    /// A record takes a slot per component: 84 records of `vec3` fit, 85 do not.
    @Test
    void anEventsRecordsTakeASlotPerComponent() {
        var fitting = Collections.nCopies(84, ScriptType.of(Shaky.class)).toArray(ScriptType[]::new);
        var moves = metering.builder()
                .mapRecord(Shaky.class, "vec3")
                .declareEvent("moves", fitting)
                .build()
                .newVm(printed::add);
        var parameters = IntStream.range(0, 84).mapToObj(i -> "p" + i).collect(Collectors.joining(", "));
        moves.load(Source.of("moves.script", "on moves(" + parameters + ") { print(\"${p0.x + p83.z}\"); }"));

        moves.raise("moves", Collections.nCopies(84, new Shaky(1, 2, 3)).toArray());

        assertThat(printed).containsExactly("4.0");
        var records = Collections.nCopies(85, ScriptType.of(Shaky.class)).toArray(ScriptType[]::new);
        assertThatThrownBy(() -> metering.builder()
                        .mapRecord(Shaky.class, "vec3")
                        .declareEvent("moves", records)
                        .build())
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("event 'moves' needs 255 parameter slots, the limit is 252");
    }

    /// An interface whose method it inherits from a non-public interface, out of the engine's reach, raises an
    /// event as any host interface does.
    @Test
    void anInterfaceInheritingItsMethodFromANonPublicOneRaisesAnEvent() {
        var noticing = metering.builder()
                .declareEvent("said", ScriptType.STRING)
                .build()
                .newVm(printed::add);
        noticing.load(Source.of("ears.script", "on said(text) { print(\"heard ${text}\"); }"));

        noticing.event("said", CallbackFixtures.Notice.class).notice("hi");

        assertThat(printed).containsExactly("heard hi");
        VmInvariants.check(noticing);
    }

    @Test
    @SuppressWarnings("NullAway")
    void declareEventRejectsInvalidPathsAndTypes() {
        var builder = metering.builder().declareEvent("player.enteredArea", ScriptType.STRING);

        assertThatThrownBy(() -> builder.declareEvent("1st", ScriptType.I32))
                .isExactlyInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> builder.declareEvent("a..b", ScriptType.I32))
                .isExactlyInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> builder.declareEvent("named", ScriptType.STRING.nullable()))
                .isExactlyInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> builder.declareEvent("nothing", ScriptType.VOID))
                .isExactlyInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> builder.declareEvent("struck", ScriptType.of(Target.class)))
                .isExactlyInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> builder.declareEvent("moved", ScriptType.of(Shaky.class)))
                .isExactlyInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> builder.declareEvent("player.enteredArea", ScriptType.STRING))
                .isExactlyInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> builder.declareEvent("player", ScriptType.STRING))
                .isExactlyInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> builder.declareEvent("player.enteredArea.gate", ScriptType.STRING))
                .isExactlyInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> builder.declareEvent("tick", (ScriptType) null))
                .isExactlyInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> builder.declareEvent(null, ScriptType.I32))
                .isExactlyInstanceOf(NullPointerException.class);
        assertThat(builder.declareEvent("player.left", ScriptType.STRING).build())
                .isNotNull();
    }
}
