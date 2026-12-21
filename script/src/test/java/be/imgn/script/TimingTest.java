package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.assertj.core.api.Assertions.tuple;

import be.imgn.script.internal.runtime.support.Meter;
import be.imgn.script.internal.runtime.support.RuntimeHooks;
import java.util.List;
import java.util.function.IntConsumer;
import java.util.function.LongPredicate;
import java.util.function.LongSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/// Timing (milestone 9 design 4): the time, the calls, and in a metered engine the steps and bytes of the budgets,
/// charged to the module whose code was entered last and to the outermost entry point. The VMs read a test clock,
/// which only the host function `host.tick(n)` advances, by `n` nanoseconds, so that every figure is exact.
class TimingTest {

    private static final String EVENT = "entity.hit";

    /// The steps a call of a metered VM may spend while its figures are compared with the meter's: far more than any
    /// function of this test spends.
    private static final long LARGE_BUDGET = 1L << 30;

    private long now;

    @BeforeEach
    void installTestClock() {
        RuntimeHooks.install(new RuntimeHooks.Hook() {
            @Override
            public void reached(String point) {}

            @Override
            public LongSupplier clock(LongSupplier standard) {
                return () -> now;
            }
        });
    }

    @AfterEach
    void removeTestClock() {
        RuntimeHooks.remove();
    }

    @Test
    void anUntimedEngineHasNoTimings() {
        var vm = Engine.create().newVm(_ -> {});
        var message = "timing needs an engine built with timing(true)";

        assertThatThrownBy(vm::moduleTimings)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(message);
        assertThatThrownBy(vm::entryPointTimings)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(message);
        assertThatThrownBy(vm::resetTimings)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(message);
    }

    @Test
    @SuppressWarnings("NullAway")
    void aTimingRejectsANullNameAndANegativeFigure() {
        assertThatThrownBy(() -> new Timing(null, 0, 0, 0, 0))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("name");
        assertThatThrownBy(() -> new Timing("combat", 0, -1, 0, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("the figures of 'combat' must not be negative: calls 0, nanoseconds -1, steps 0, allocated"
                        + " bytes 0");
        assertThatThrownBy(() -> new Timing("combat", -1, 0, 0, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Timing("combat", 0, 0, -1, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Timing("combat", 0, 0, 0, -1)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void anExportedFunctionAndAnInitialiserChargeTheirModuleAndEntryPoint() {
        var vm = timedVm(Engine.builder());
        vm.load(Source.of("combat.script", """
                host.tick(5);
                export fn update(n: i32) { host.tick(n); }
                """));

        vm.call("combat", "update", 100);
        vm.function("combat", "update", IntConsumer.class).accept(10);

        assertThat(vm.moduleTimings()).containsExactly(new Timing("combat", 3, 115, 0, 0));
        assertThat(vm.entryPointTimings())
                .containsExactly(
                        new Timing("initializer combat", 1, 5, 0, 0),
                        new Timing("function combat.update", 2, 110, 0, 0));
    }

    @Test
    void aHostRaiseChargesTheModuleOfEachHandlerAndTheEvent() {
        var vm = timedVm(Engine.builder().declareEvent(EVENT, ScriptType.I32));
        vm.load(Source.of("first.script", "on entity.hit(n) { host.tick(n); }"));
        vm.load(Source.of("second.script", "on entity.hit(n) { host.tick(2 * n); }"));
        vm.load(Source.of(
                "third.script", "on entity.hit(n) { host.tick(3 * n); }\non entity.hit(n) { host.tick(n); }"));

        vm.raise(EVENT, 10);

        assertThat(vm.moduleTimings())
                .containsExactly(
                        new Timing("first", 2, 10, 0, 0),
                        new Timing("second", 2, 20, 0, 0),
                        new Timing("third", 3, 40, 0, 0));
        assertThat(vm.entryPointTimings()).contains(new Timing("event entity.hit", 1, 70, 0, 0));
    }

    /// A script raise's handlers are charged to their modules, though their budget is the raiser's (milestone 8
    /// design ED5): a slow handler of a mod is not hidden behind the module that raised the event.
    @Test
    void aScriptRaiseChargesTheHandlersModuleForTheHandlerAndTheRaiserForTheRest() {
        var vm = timedVm(Engine.builder().declareEvent(EVENT, ScriptType.I32));
        vm.load(Source.of("mod.script", "on entity.hit(n) { host.tick(10 * n); }"));
        vm.load(Source.of("game.script", """
                export fn fire() {
                    host.tick(1);
                    events.entity.hit.raise(2);
                    host.tick(4);
                }
                """));
        vm.resetTimings();

        vm.call("game", "fire");

        assertThat(vm.moduleTimings()).containsExactly(new Timing("mod", 1, 20, 0, 0), new Timing("game", 1, 5, 0, 0));
        assertThat(vm.entryPointTimings()).containsExactly(new Timing("function game.fire", 1, 25, 0, 0));
    }

    /// A Java callback is charged to the module of its function, read from the function value, at any nesting, and
    /// is an entry point named by the function's identity when Java calls it outside any call.
    @Test
    void aCallbackIsChargedToItsFunctionsModuleAndNamedByItsIdentity() {
        var box = new SaveFixtures.CheckBox();
        var vm = timedVm(Engine.builder()
                .declareClass(CallbackFixtures.IntCheck.class)
                .declareClass(SaveFixtures.CheckBox.class));
        vm.defineReadOnlyVariable("box", ScriptType.of(SaveFixtures.CheckBox.class), box);
        vm.defineFunction("host.check", IntConsumer.class, n -> box.get().test(n));
        vm.load(Source.of("combat.script", """
                fn check(n: i32) -> bool {
                    host.tick(n);
                    return n > 0;
                }
                box.put(check);
                """));
        vm.load(Source.of("other.script", """
                export fn run() {
                    host.tick(1);
                    host.check(5);
                    host.tick(2);
                }
                """));
        vm.resetTimings();

        var passed = box.get().test(30);
        vm.call("other", "run");

        assertThat(passed).isTrue();
        assertThat(vm.moduleTimings())
                .containsExactly(new Timing("combat", 2, 35, 0, 0), new Timing("other", 1, 3, 0, 0));
        assertThat(vm.entryPointTimings())
                .containsExactly(
                        new Timing("callback combat.check", 1, 30, 0, 0), new Timing("function other.run", 1, 8, 0, 0));
    }

    /// Time is inclusive: a call of another module's function is charged to the caller.
    @Test
    void aCallOfAnotherModulesFunctionIsChargedToTheCaller() {
        var vm = timedVm(Engine.builder());
        vm.load(Source.of("lib.script", "export fn work() { host.tick(7); }"));
        vm.load(Source.of("game.script", """
                import lib;
                export fn update() {
                    lib.work();
                    host.tick(1);
                }
                """));
        vm.resetTimings();

        vm.call("game", "update");

        assertThat(vm.moduleTimings()).containsExactly(new Timing("game", 1, 8, 0, 0));
    }

    /// A host entry nested in a call, with an owner, switches to its module and restores the caller's when it ends,
    /// and is not an entry point of its own.
    @Test
    void aNestedEntrySwitchesToItsModuleAndRestoresTheCallers() {
        var vm = timedVm(Engine.builder());
        vm.defineFunction("host.inner", IntConsumer.class, n -> vm.call("inner", "work", n));
        vm.load(Source.of("inner.script", "export fn work(n: i32) { host.tick(n); }"));
        vm.load(Source.of("outer.script", """
                export fn run() {
                    host.tick(1);
                    host.inner(10);
                    host.tick(2);
                }
                """));
        vm.resetTimings();

        vm.call("outer", "run");

        assertThat(vm.moduleTimings())
                .containsExactly(new Timing("inner", 1, 10, 0, 0), new Timing("outer", 1, 3, 0, 0));
        assertThat(vm.entryPointTimings()).containsExactly(new Timing("function outer.run", 1, 13, 0, 0));
    }

    @Test
    void callsAreCountedAndTheFiguresReset() {
        var vm = timedVm(Engine.builder());
        vm.load(Source.of("combat.script", "export fn update(n: i32) { host.tick(n); }"));
        var update = vm.function("combat", "update", IntConsumer.class);
        update.accept(1);
        update.accept(2);
        update.accept(3);
        var before = vm.moduleTimings();

        vm.resetTimings();
        var reset = vm.moduleTimings();
        update.accept(4);

        assertThat(before).containsExactly(new Timing("combat", 4, 6, 0, 0));
        assertThat(reset).isEmpty();
        assertThat(vm.moduleTimings()).containsExactly(new Timing("combat", 1, 4, 0, 0));
        assertThat(vm.entryPointTimings()).containsExactly(new Timing("function combat.update", 1, 4, 0, 0));
    }

    /// A VM's timing starts on and can be turned off and on between calls: only the calls made while it is on are
    /// counted and timed, those of a handle made while it was off included, and a raise and a transaction while it
    /// is off charge nothing either.
    @Test
    void onlyTheCallsMadeWhileTimingIsOnAreCounted() {
        var vm = timedVm(Engine.builder().declareEvent(EVENT, ScriptType.I32));
        vm.load(Source.of("combat.script", """
                export fn update(n: i32) { host.tick(n); }
                on entity.hit(n) { host.tick(n); }
                """));
        vm.resetTimings();
        var update = vm.function("combat", "update", IntConsumer.class);
        update.accept(1);

        vm.timing(false);
        vm.timing(false);
        update.accept(2);
        vm.call("combat", "update", 4);
        var offHandle = vm.function("combat", "update", IntConsumer.class);
        offHandle.accept(8);
        vm.raise(EVENT, 16);
        vm.transaction(() -> update.accept(32));
        var whileOff = vm.entryPointTimings();
        vm.timing(true);
        offHandle.accept(64);
        vm.raise(EVENT, 128);

        assertThat(whileOff).containsExactly(new Timing("function combat.update", 1, 1, 0, 0));
        assertThat(vm.entryPointTimings())
                .containsExactly(
                        new Timing("function combat.update", 2, 65, 0, 0),
                        new Timing("event entity.hit", 1, 128, 0, 0));
        assertThat(vm.moduleTimings()).containsExactly(new Timing("combat", 3, 193, 0, 0));
    }

    /// A VM of an untimed engine accepts its timing turned off, which it is, but not on; no VM's timing changes
    /// during a call.
    @Test
    void timingIsTurnedOnOnlyInATimedEngineAndOnlyBetweenCalls() {
        var untimed = Engine.create().newVm(_ -> {});
        untimed.timing(false);
        assertThatThrownBy(() -> untimed.timing(true))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("timing needs an engine built with timing(true)");

        var vm = timedVm(Engine.builder());
        vm.defineFunction("host.off", Runnable.class, () -> vm.timing(false));
        vm.load(Source.of("combat.script", "export fn run() { host.off(); }"));
        vm.resetTimings();
        var trap = catchThrowableOfType(ScriptTrap.class, () -> vm.call("combat", "run"));

        assertThat(trap.getCause())
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("a VM's timing can be turned on or off only between calls into it");
        assertThat(vm.entryPointTimings()).containsExactly(new Timing("function combat.run", 1, 0, 0, 0));
    }

    @Test
    void aTrappingCallIsCharged() {
        var vm = timedVm(Engine.builder());
        vm.load(Source.of("combat.script", """
                var zero = 0;
                export fn fail() -> i32 {
                    host.tick(9);
                    return 1 / zero;
                }
                export fn update() { host.tick(1); }
                """));
        vm.resetTimings();

        assertThatThrownBy(() -> vm.call("combat", "fail")).isInstanceOf(ScriptTrap.class);
        vm.call("combat", "update");

        assertThat(vm.moduleTimings()).containsExactly(new Timing("combat", 2, 10, 0, 0));
        assertThat(vm.entryPointTimings())
                .containsExactly(
                        new Timing("function combat.fail", 1, 9, 0, 0),
                        new Timing("function combat.update", 1, 1, 0, 0));
    }

    /// A dispatch that a trap ends, the listener's exception leaving it and the call that raised it, leaves the
    /// timer's modules as they were: the next calls are charged as usual.
    @Test
    void aDispatchEndedByATrapRestoresTheModules() {
        var vm = timedVm(Engine.builder().declareEvent(EVENT, ScriptType.I32));
        vm.load(Source.of("mod.script", """
                var zero = 0;
                on entity.hit(n) {
                    host.tick(n);
                    print(n / zero);
                }
                """));
        vm.load(Source.of("game.script", """
                export fn fire() {
                    host.tick(1);
                    events.entity.hit.raise(10);
                }
                export fn update() { host.tick(2); }
                """));
        vm.setEventTrapListener((_, trap) -> {
            throw new IllegalStateException("listener", trap);
        });
        vm.resetTimings();

        assertThatThrownBy(() -> vm.call("game", "fire")).isInstanceOf(ScriptTrap.class);
        vm.call("game", "update");
        vm.setEventTrapListener((_, _) -> {});
        vm.raise(EVENT, 100);

        assertThat(vm.moduleTimings()).containsExactly(new Timing("mod", 2, 110, 0, 0), new Timing("game", 2, 3, 0, 0));
    }

    @Test
    void snippetsAndTransactionsAreEntryPointsOfNoModule() {
        var vm = timedVm(Engine.builder());
        vm.load(Source.of("combat.script", "export fn update(n: i32) { host.tick(n); }"));
        vm.resetTimings();

        vm.evaluate("host.tick(3)");
        vm.snippet("host.tick(4)", Runnable.class).run();
        vm.transaction(() -> vm.call("combat", "update", 6));

        assertThat(vm.moduleTimings()).containsExactly(new Timing("combat", 1, 6, 0, 0));
        assertThat(vm.entryPointTimings())
                .containsExactly(new Timing("snippet", 2, 7, 0, 0), new Timing("transaction", 1, 6, 0, 0));
    }

    /// A module reloaded keeps its figures under its name.
    @Test
    void aReloadedModuleKeepsItsFigures() {
        var vm = timedVm(Engine.builder());
        vm.load(Source.of("combat.script", "export fn update() { host.tick(1); }"));
        vm.call("combat", "update");

        vm.reload(List.of(Source.of("combat.script", "export fn update() { host.tick(10); }")));
        vm.call("combat", "update");

        assertThat(vm.moduleTimings())
                .extracting(Timing::name, Timing::nanoseconds)
                .containsExactly(tuple("combat", 11L));
    }

    /// Figures are not state: a save carries none, and a restored VM reports what it consumed since its creation, its
    /// modules named as in the save; a variable the save lacks is initialised under the module's initializer.
    @Test
    void aRestoredVmReportsOnlyWhatItConsumedItself() {
        var engine = Engine.builder().timing(true).build();
        var vm = timedVm(engine);
        vm.load(Source.of("combat.script", """
                var hits = 0;
                export fn update() { host.tick(1); hits += 1; }
                """));
        vm.call("combat", "update");
        var save = SavedVm.parse(vm.save());
        var restored = timedVm(engine);
        now += 1000;

        restored.restore(save, List.of(engine.compile(Source.of("combat.script", """
                var hits = 0;
                var bonus = tick(5);
                export fn update() { host.tick(10); hits += bonus; }
                fn tick(n: i32) -> i32 { host.tick(n); return n; }
                """), restored.definitions())));
        restored.call("combat", "update");

        assertThat(restored.moduleTimings()).containsExactly(new Timing("combat", 2, 15, 0, 0));
        assertThat(restored.entryPointTimings())
                .containsExactly(
                        new Timing("initializer combat", 1, 5, 0, 0),
                        new Timing("function combat.update", 1, 10, 0, 0));
        assertThat(vm.moduleTimings()).containsExactly(new Timing("combat", 2, 1, 0, 0));
    }

    /// In a metered engine, a module's and an entry point's steps and bytes are what the meter charged: the least
    /// budget under which the same call does not trap.
    @Test
    void stepsAndBytesAreWhatTheMeterCharged() {
        var vm = timedVm(Engine.builder().metering(true));
        vm.load(Source.of("combat.script", """
                export fn spin(n: i32) -> i32 {
                    var i = 0;
                    var kept: List<i32> = [];
                    while i < n {
                        i += 1;
                        kept.add(i);
                    }
                    return kept.length;
                }
                """));
        var steps = leastBudget(budget -> succeeds(vm, ResourceLimits.DEFAULT.withExecutionBudget(budget), () -> {
            vm.call("combat", "spin", 50);
        }));
        var bytes = leastBudget(budget -> succeeds(vm, ResourceLimits.DEFAULT.withAllocationBudget(budget), () -> {
            vm.call("combat", "spin", 50);
        }));
        vm.setLimits(ResourceLimits.DEFAULT.withExecutionBudget(LARGE_BUDGET));
        vm.resetTimings();

        vm.call("combat", "spin", 50);

        assertThat(steps).isPositive();
        assertThat(bytes).isPositive();
        assertThat(vm.moduleTimings()).containsExactly(new Timing("combat", 1, 0, steps, bytes));
        assertThat(vm.entryPointTimings()).containsExactly(new Timing("function combat.spin", 1, 0, steps, bytes));
    }

    /// A host raise grants each module a share of its own (milestone 8 design ED1): each module is charged what its
    /// handlers spent of its share, and the event what they all spent.
    @Test
    void aGrantingHostRaiseChargesEachModuleWhatItsShareSpent() {
        var vm = timedVm(Engine.builder().metering(true).declareEvent(EVENT, ScriptType.I32));
        vm.load(Source.of("first.script", "on entity.hit(n) { var i = 0; while i < n { i += 1; } }"));
        vm.load(Source.of("second.script", "on entity.hit(n) { var i = 0; while i < 3 * n { i += 1; } }"));
        var first = handlerSteps(vm, "second");
        var second = handlerSteps(vm, "first");
        vm.setLimits(ResourceLimits.DEFAULT.withExecutionBudget(LARGE_BUDGET));
        vm.resetTimings();

        vm.raise(EVENT, 40);

        assertThat(second).isGreaterThan(first);
        assertThat(vm.moduleTimings())
                .containsExactly(new Timing("first", 1, 0, first, 0), new Timing("second", 1, 0, second, 0));
        assertThat(vm.entryPointTimings()).containsExactly(new Timing("event entity.hit", 1, 0, first + second, 0));
    }

    /// A script raise's handlers spend the raiser's share (milestone 8 design ED5), but are charged to their module:
    /// the raiser is charged the rest of what the call spent.
    @Test
    void aScriptRaiseChargesTheHandlersStepsToItsModule() {
        var vm = timedVm(Engine.builder().metering(true).declareEvent(EVENT, ScriptType.I32));
        vm.load(Source.of("mod.script", "on entity.hit(n) { var i = 0; while i < n { i += 1; } }"));
        vm.load(Source.of("game.script", """
                export fn fire(n: i32) {
                    var i = 0;
                    while i < n { i += 1; }
                    events.entity.hit.raise(n);
                }
                """));
        var handler = handlerSteps(vm, "game");
        var call = leastBudget(budget -> succeeds(vm, ResourceLimits.DEFAULT.withExecutionBudget(budget), () -> {
            vm.call("game", "fire", 40);
        }));
        vm.setLimits(ResourceLimits.DEFAULT.withExecutionBudget(LARGE_BUDGET));
        vm.resetTimings();

        vm.call("game", "fire", 40);

        assertThat(vm.moduleTimings())
                .containsExactly(new Timing("mod", 1, 0, handler, 0), new Timing("game", 1, 0, call - handler, 0));
        assertThat(vm.entryPointTimings()).containsExactly(new Timing("function game.fire", 1, 0, call, 0));
    }

    /// The trap listener runs on a share of its own (milestone 8 design ED6), between a charge and a re-read:
    /// the trapping handler's module is charged what the handler spent on the dispatch's share, and a module
    /// the listener calls what that call spent on the listener's share, neither the other's.
    /// The handler's module is also charged its trap (milestone 8 design ED4), which the least budget under which
    /// the raise succeeds omits.
    @Test
    void aTrapListenersCallsAreChargedApartFromTheTrappingHandler() {
        var vm = timedVm(Engine.builder().metering(true).declareEvent(EVENT, ScriptType.I32));
        vm.load(Source.of("mod.script", """
                var zero = 0;
                on entity.hit(n) {
                    host.tick(n);
                    var i = 0;
                    while i < n { i += 1; }
                    print(n / zero);
                }
                """));
        vm.load(Source.of("log.script", """
                export fn note(n: i32) {
                    host.tick(n);
                    var i = 0;
                    while i < 3 * n { i += 1; }
                }
                """));
        var noting = new boolean[1];
        vm.setEventTrapListener((_, trap) -> {
            if (trap.kind() == TrapKind.EXECUTION_BUDGET_EXCEEDED) {
                throw trap;
            }
            if (noting[0]) {
                vm.call("log", "note", 7);
            }
        });
        var handler = leastBudget(budget -> succeeds(vm, ResourceLimits.DEFAULT.withExecutionBudget(budget), () -> {
            vm.raise(EVENT, 40);
        }));
        var note = leastBudget(budget -> succeeds(vm, ResourceLimits.DEFAULT.withExecutionBudget(budget), () -> {
            vm.call("log", "note", 7);
        }));
        vm.setLimits(ResourceLimits.DEFAULT.withExecutionBudget(LARGE_BUDGET));
        noting[0] = true;
        vm.resetTimings();

        vm.raise(EVENT, 40);

        assertThat(vm.moduleTimings())
                .containsExactly(
                        new Timing("mod", 1, 40, handler + Meter.TRAP_STEPS, Meter.TRAP_BYTES),
                        new Timing("log", 1, 7, note, 0));
        assertThat(vm.entryPointTimings())
                .containsExactly(
                        new Timing("event entity.hit", 1, 47, handler + Meter.TRAP_STEPS + note, Meter.TRAP_BYTES));
    }

    /// A tick is the entry point `tick`, which belongs to no module, and each resume is charged to the module of
    /// the coroutine's function, whichever module started it (milestone 10 design 7.1).
    @Test
    void aTickChargesEachResumeToTheModuleOfItsFunction() {
        var vm = timedVm(Engine.builder());
        vm.load(Source.of("quests.script", """
                export coroutine fn walk(n: i32) {
                    while true {
                        wait next;
                        host.tick(n);
                    }
                }
                """));
        vm.load(Source.of("game.script", """
                import quests;
                coroutine fn idle() {
                    while true {
                        wait next;
                        host.tick(1);
                    }
                }
                start quests.walk(10);
                start idle();
                """));
        vm.resetTimings();

        vm.advance(0.5f);
        vm.advance(0.5f);

        assertThat(vm.moduleTimings())
                .containsExactly(new Timing("quests", 2, 20, 0, 0), new Timing("game", 2, 2, 0, 0));
        assertThat(vm.entryPointTimings()).containsExactly(new Timing("tick", 2, 22, 0, 0));
    }

    /// In a metered VM, a resume's steps are charged to its function's module too, on the share of the module that
    /// started it, which a tick grants afresh.
    @Test
    void aMeteredTickChargesTheStepsOfEachResume() {
        var vm = timedVm(Engine.builder().metering(true));
        vm.setLimits(ResourceLimits.DEFAULT.withExecutionBudget(LARGE_BUDGET));
        vm.load(Source.of("quests.script", """
                export coroutine fn walk() {
                    while true {
                        wait next;
                        host.tick(10);
                    }
                }
                """));
        vm.load(Source.of("game.script", "import quests;\nstart quests.walk();"));
        vm.resetTimings();

        vm.advance(0.5f);

        var quests = vm.moduleTimings().getFirst();
        assertThat(quests.name()).isEqualTo("quests");
        assertThat(quests.calls()).isEqualTo(1);
        assertThat(quests.steps()).isPositive();
        assertThat(vm.entryPointTimings()).containsExactly(new Timing("tick", 1, 10, quests.steps(), 0));
    }

    /// Returns a VM of a timed engine built by `builder`, whose host function `host.tick(n)` advances the test
    /// clock by `n` nanoseconds.
    private Vm timedVm(Engine.Builder builder) {
        return timedVm(builder.timing(true).build());
    }

    /// Returns a VM of `engine`, a timed engine, whose host function `host.tick(n)` advances the test clock by `n`
    /// nanoseconds.
    private Vm timedVm(Engine engine) {
        var vm = engine.newVm(_ -> {});
        vm.defineFunction("host.tick", IntConsumer.class, n -> now += n);
        return vm;
    }

    /// Returns the steps the handlers of `entity.hit` spend when it is raised with 40 from the host, the module
    /// `disabled` disabled meanwhile, so that only the other module's handlers run.
    private static long handlerSteps(Vm vm, String disabled) {
        vm.disableModule(disabled);
        var steps = leastBudget(budget -> succeeds(vm, ResourceLimits.DEFAULT.withExecutionBudget(budget), () -> {
            vm.raise(EVENT, 40);
        }));
        vm.enableModule(disabled);
        return steps;
    }

    /// Returns whether `call` runs without a trap in `vm` under `limits`.
    private static boolean succeeds(Vm vm, ResourceLimits limits, Runnable call) {
        vm.setLimits(limits);
        try {
            call.run();
            return true;
        } catch (ScriptTrap _) {
            return false;
        }
    }

    /// Returns the least budget under which `succeeds` holds, which holds for every larger one.
    private static long leastBudget(LongPredicate succeeds) {
        var low = 1L;
        var high = LARGE_BUDGET;
        while (low < high) {
            var middle = low + (high - low) / 2;
            if (succeeds.test(middle)) {
                high = middle;
            } else {
                low = middle + 1;
            }
        }
        return high;
    }
}
