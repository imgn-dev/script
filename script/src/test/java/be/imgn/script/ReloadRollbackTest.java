package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.internal.runtime.LinkageSnapshot;
import be.imgn.script.internal.runtime.VmInvariants;
import be.imgn.script.internal.runtime.support.RuntimeHooks;
import java.lang.invoke.MethodHandles;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.IntSupplier;
import java.util.function.IntUnaryOperator;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.EnumSource;

/// Milestone 7 design 11.5: a reload that fails after its first phase leaves the VM as it was. A test hook
/// fails the reload after each change its switch makes ([RuntimeHooks#RELOAD_SWITCH]), in phases 2 to 4, and
/// phase 3 fails by itself: an initialiser that traps, a host function that throws an exception or an `Error`,
/// a handler registration that fails partway. After each failure the VM's linkage ([LinkageSnapshot]), save,
/// counts and invariants are those of before; every kind of handle the host took before runs the old code: an
/// exported call from another module, `vm.function` handles, Java-held functions (frozen copies among them), a
/// [GlobalVariable] of a publication, snippet handles and cached `vm.evaluate` text; the subscriptions that
/// existed before stay, one whose handler the round trip rebuilt included (S6, R2-S2); and the same reload then
/// succeeds, giving the save of a VM in which it never failed. What the reload's new code handed out meanwhile
/// traps or is refused, and what the design leaves undone is shown, one test each.
@ParameterizedClass
@EnumSource(Metering.class)
class ReloadRollbackTest {

    private static final String UNAVAILABLE = "function unavailable";

    private static final String LOCKED = "the VM's modules and definitions cannot change during a restore or reload";

    /// The module the scenario reloads: a kept and a retired publication, a kept published variable, a struct
    /// whose layout changes, a subscription and a declared handler, a kept and a removed exported function, and
    /// lambdas handed to Java.
    private static final String LIB = """
            export struct Hit { amount: i32 }
            export global fn twice(n: i32) -> i32 { return n * 2; }
            export global fn label() -> Hit { return Hit { amount: 1 }; }
            export global var level = 3;
            var hits = [Hit { amount: 1 }];
            export var count = 0;
            var sub = events.hit.subscribe(fn(n: i32) => print("lib sub ${n}"));
            on hit(n: i32) { count += n; }
            export fn bump() -> i32 { count += 1; return count + hits.length; }
            export fn gone() -> i32 { return 9; }
            export fn arm() {
                let h = hits;
                host.keeper.keep(fn() => print("lib ${h.length}"));
                host.keeper.keepCheck(fn(n: i32) => n > count);
            }
            """;

    /// A module outside the batch, which links the reloaded one.
    private static final String USER = """
            import lib;
            var f = lib.bump;
            var other = events.hit.subscribe(fn(n: i32) => print("user ${n}"));
            export fn run() -> i32 { return lib.bump() + f() + twice(1) + level; }
            export fn arm() { let s = other; host.keeper.keep(fn() => s.cancel()); }
            export fn listen(f: fn(i32)) -> Subscription { return events.hit.subscribe(f); }
            """;

    /// The new version of [#LIB]: its new published variable's initialiser calls the host's `probe`.
    private static final String NEW_LIB = """
            export struct Hit { amount: i32, kind: i32 = 2 }
            export global fn twice(n: i32) -> i32 { return n * 3; }
            export global fn label() -> Hit { return Hit { amount: 5 }; }
            export global var level = 3;
            export global var fresh = 100 / probe();
            var hits = [Hit { amount: 1 }];
            export var count = 0;
            var sub = events.hit.subscribe(fn(n: i32) => print("lib sub ${n}"));
            on hit(n: i32) { count += n * 10; }
            export fn bump() -> i32 { count += 100; return count + hits.length; }
            export fn added() -> i32 { return 4; }
            export fn arm() {
                let h = hits;
                host.keeper.keep(fn() => print("lib ${h.length}"));
                host.keeper.keepCheck(fn(n: i32) => n > count);
            }
            """;

    /// An addition that replaces a host function, publishes, subscribes (also through a module outside the
    /// batch), raises an event, draws a random number and writes a host variable in its initialiser, which calls
    /// the host's `probe`.
    private static final String EXTRA = """
            import lib;
            import user;
            export global fn roll(sides: i32) -> i32 { return sides * 10; }
            export global var bonus = 5;
            var seen = lib.bump() + 10 / probe() + random.range(1, 6);
            var mine = events.hit.subscribe(fn(n: i32) => print("extra sub ${n}"));
            var heard = user.listen(fn(n: i32) => print("extra listener ${n}"));
            on hit(n: i32) { print("extra ${n}"); }
            gold = 99;
            host.held = host.keeper;
            events.hit.raise(7);
            export fn read() -> i32 { return seen; }
            """;

    private final Engine engine;

    private final List<CompiledModule> modules;

    private final List<CompiledModule> reload;

    /// What [Scenario#exercise()] gives in a VM that never reloaded.
    private final List<String> exercised;

    /// The save of a VM that was exercised, then reloaded.
    private final byte[] reloaded;

    ReloadRollbackTest(Metering metering) {
        engine = metering.builder()
                .declareEvent("hit", ScriptType.I32)
                .declareClass(CallbackFixtures.Callback.class)
                .declareClass(CallbackFixtures.IntCheck.class)
                .declareClass(CallbackFixtures.Keeper.class)
                .declareHostArray("cells", ScriptType.I32)
                .saveHostArray("cells")
                .build();
        var scratch = engine.newVm(_ -> {});
        defineHost(scratch, new CallbackFixtures.Keeper(), () -> 1);
        modules = scratch.loadAll(List.of(Source.of("lib.script", LIB), Source.of("user.script", USER)));
        scratch.permitReplacement("roll", "extra");
        reload = engine.compileReload(
                List.of(Source.of("lib.script", NEW_LIB), Source.of("extra.script", EXTRA)), scratch.definitions());
        var control = new Scenario();
        exercised = control.exercise();
        control.reload();
        reloaded = control.vm.save();
    }

    @AfterEach
    void removeTheHook() {
        RuntimeHooks.remove();
    }

    // Every change.

    @Test
    void aFailureAfterAnyChangeOfTheSwitchRollsTheReloadBack() {
        var changes = changesOfTheReload();
        assertThat(changes).as("the changes of the switch, the fault points").isEqualTo(48);

        for (var at = 1; at <= changes; at++) {
            var scenario = new Scenario();
            assertRolledBack(
                    scenario, failingAt(new FaultAt(at), scenario), InjectedFault.class, "a failure at change " + at);
        }
    }

    // Failures of phase 3.

    @Test
    void anInitialiserThatTrapsRollsTheReloadBack() {
        var replaced = new Scenario();
        replaced.probed = () -> 0;
        assertRolledBack(replaced, replaced::reload, ScriptTrap.class, "a trap in the replaced module");

        var added = new Scenario();
        var calls = new int[1];
        added.probed = () -> calls[0]++ == 0 ? 1 : 0;
        assertRolledBack(added, added::reload, ScriptTrap.class, "a trap in the addition");
    }

    /// A host function that an initialiser calls throws an exception or an `Error`: the reload rolls back
    /// and the throwable propagates, a stack overflow as the trap `call depth exceeded`.
    @Test
    void aHostFunctionThatThrowsRollsTheReloadBack() {
        var failing = new Scenario();
        failing.probed = () -> {
            throw new IllegalStateException("probe failed");
        };
        assertRolledBack(failing, failing::reload, ScriptTrap.class, "an exception, the trap `java exception`");
        var exhausted = new Scenario();
        exhausted.probed = () -> {
            throw new OutOfMemoryError("simulated by the host");
        };
        assertRolledBack(exhausted, exhausted::reload, OutOfMemoryError.class, "an exhausted heap");
        var overflown = new Scenario();
        overflown.probed = () -> {
            throw new StackOverflowError();
        };
        assertRolledBack(overflown, overflown::reload, ScriptTrap.class, "a stack overflow, a trap");
    }

    /// The registration of the batch's declared handlers fails after the first one: an allocation of the
    /// registry fails.
    @Test
    void aHandlerRegistrationThatFailsPartwayRollsTheReloadBack() {
        var scenario = new Scenario();
        var registering = new int[1];
        RuntimeHooks.Hook failing = point -> {
            if (point.equals(RuntimeHooks.ALLOCATION) && isRegisteringAHandler() && registering[0]++ == 1) {
                throw new OutOfMemoryError("simulated in a registry");
            }
        };

        assertRolledBack(scenario, failingAt(failing, scenario), OutOfMemoryError.class, "a failed registration");
        assertThat(registering[0]).isEqualTo(2);
    }

    private static boolean isRegisteringAHandler() {
        return StackWalker.getInstance()
                .walk(frames -> frames.anyMatch(frame -> frame.getClassName().endsWith(".EventRegistry")
                        && frame.getMethodName().equals("register")));
    }

    // Failures of phase 2 and of phase 1.

    @Test
    void anErrorDuringTheSwitchRollsTheReloadBack() {
        var scenario = new Scenario();
        var failing = new FaultAt(20, () -> {
            throw new OutOfMemoryError("simulated in the switch");
        });

        assertRolledBack(scenario, failingAt(failing, scenario), OutOfMemoryError.class, "an error in the switch");
    }

    /// A converter that throws fails the reload in its first phase, as a rejected value (X10): nothing changed.
    @Test
    void aConverterThatThrowsLeavesTheVmUnchanged() {
        var scenario = new Scenario();
        var changedType = NEW_LIB.replace("var hits = [Hit { amount: 1 }];", "var hits = [\"a\"];");

        assertRolledBack(
                scenario,
                () -> scenario.vm.reload(
                        List.of(Source.of("lib.script", changedType), Source.of("extra.script", EXTRA)),
                        _ -> Resolution.convert(_ -> {
                            throw new IllegalStateException("no conversion");
                        })),
                StateMismatchException.class,
                "a converter that throws");
    }

    /// The round trip binds the values of a module outside the batch through its installed links: a match that
    /// fails leaves them as they were, the slots of its functions and lambdas included.
    @Test
    void aFailedMatchLeavesTheLinksOfAModuleOutsideTheBatchAsTheyWere() {
        var vm = engine.newVm(_ -> {});
        vm.loadAll(List.of(
                Source.of(
                        "keep.script",
                        "fn own() -> i32 { return 1; }\nvar held: List<fn() -> i32> = [own, fn() => 2];\n"
                                + "export fn sum() -> i32 { var s = 0; for f in held { s += f(); } return s; }"),
                Source.of("changed.script", "var x = 1;")));
        var before = new Before(vm);

        assertThatThrownBy(
                        () -> vm.reload(List.of(Source.of("changed.script", "var x = \"a\";")), _ -> Resolution.fail()))
                .isInstanceOf(StateMismatchException.class);

        before.assertSameIn(vm);
        assertThat(vm.call("keep", "sum")).isEqualTo(3);
    }

    // The rollback that fails.

    /// Only if the rollback itself fails is the VM left unusable: every kind of handle then refuses.
    @Test
    void aRollbackThatFailsLeavesTheVmUnusable() {
        var scenario = new Scenario();
        var vm = scenario.vm;
        var cells = vm.hostArray("cells");
        var random = vm.random();
        RuntimeHooks.Hook failing = point -> {
            if (point.equals(RuntimeHooks.RELOAD_ROLLBACK)) {
                throw new IllegalStateException("the rollback failed");
            }
            if (point.equals(RuntimeHooks.RELOAD_SWITCH)) {
                throw new InjectedFault(1);
            }
        };

        assertThatThrownBy(failingAt(failing, scenario))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("the rollback failed");

        List<ThrowingCallable> uses = List.of(
                () -> vm.call("lib", "bump"),
                () -> vm.evaluate("1"),
                vm::save,
                scenario::reload,
                () -> vm.defineVariable("silver", ScriptType.I32, 1),
                scenario.bump::getAsInt,
                scenario.twiceLevel::getAsInt,
                scenario.level::get,
                () -> cells.setLength(0),
                () -> random.seed(3),
                () -> ((CallbackFixtures.IntCheck) scenario.keeper.at(1)).test(1));
        for (var use : uses) {
            assertThatThrownBy(use)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("this VM's reload failed; create a new VM");
        }
    }

    // What the new code handed out.

    /// What the host took from the new code during phase 3, and what the new code gave Java or subscribed,
    /// through a module outside the batch included, traps or is refused once the reload rolls back, or runs the
    /// old code where it is a holder the reload keeps: a snippet handle made during phase 3 uses the old
    /// definitions (R2-S7).
    @Test
    void whatTheNewCodeHandedOutTrapsOrRunsTheOldCodeAfterTheRollback() {
        var scenario = new Scenario();
        var vm = scenario.vm;
        var taken = new Taken();
        var calls = new int[1];
        scenario.probed = () -> {
            if (calls[0]++ == 1) {
                taken.take(vm);
            }
            return 1;
        };

        assertThatThrownBy(failingAt(new FaultAt(changesOfTheReload()), scenario))
                .isInstanceOf(InjectedFault.class);

        assertThat(taken.label).as("the new definitions during the reload").isEqualTo(5);
        assertThat(taken.twice.getAsInt()).isEqualTo(8);
        assertThat(vm.evaluate("label().amount")).isEqualTo(1);
        assertThatThrownBy(taken.fresh::getAsInt).isInstanceOf(CompilationException.class);
        assertThatThrownBy(Objects.requireNonNull(taken.freshVariable)::get)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("the definition of global variable 'fresh' was retired by a reload");
        assertThat(taken.bump.getAsInt())
                .as("a kept host call site, the old code")
                .isEqualTo(2);
        assertUnavailable(taken.added::getAsInt);
        assertUnavailable(((CallbackFixtures.Callback) scenario.keeper.at(3))::run);
        assertUnavailable(() -> ((CallbackFixtures.IntCheck) scenario.keeper.at(4)).test(1));
        scenario.printed.clear();
        vm.raise("hit", 1);
        assertThat(scenario.printed).containsExactly("lib sub 1", "user 1");
        VmInvariants.check(vm);
    }

    // What the rollback leaves undone (design 11.5's documented exceptions).

    /// What the new initialisers printed, what the host functions they called did, and the Java objects they
    /// changed stay as they are; the host variables they wrote are VM state, put back.
    @Test
    void whatTheNewInitialisersDidOutsideTheVmStays() {
        var scenario = new Scenario();
        var probes = new int[1];
        scenario.probed = () -> {
            if (probes[0]++ == 1) {
                scenario.vm.call("lib", "arm");
            }
            return 1;
        };

        assertThatThrownBy(failingAt(new FaultAt(changesOfTheReload()), scenario))
                .isInstanceOf(InjectedFault.class);

        assertThat(scenario.printed).containsExactly("lib sub 7", "user 7", "extra listener 7", "extra sub 7");
        assertThat(probes[0]).isEqualTo(2);
        assertThat(scenario.keeper.at(4))
                .as("what the new code gave Java")
                .isInstanceOf(CallbackFixtures.IntCheck.class);
        assertThat(scenario.gold.get()).isEqualTo(1);
    }

    /// A subscription that existed before the reload, which code of phase 3 cancels through a handle, stays
    /// cancelled.
    @Test
    void aSubscriptionCancelledThroughAHandleDuringTheReloadStaysCancelled() {
        var scenario = new Scenario();
        scenario.probed = () -> {
            ((CallbackFixtures.Callback) scenario.keeper.at(2)).run();
            return 1;
        };

        assertThatThrownBy(failingAt(new FaultAt(changesOfTheReload()), scenario))
                .isInstanceOf(InjectedFault.class);

        VmInvariants.check(scenario.vm);
        scenario.printed.clear();
        scenario.vm.raise("hit", 1);
        assertThat(scenario.printed).containsExactly("lib sub 1");
    }

    /// The elements an initialiser writes into a host array are the host's: they stay.
    @Test
    void elementsWrittenIntoAHostArrayStay() {
        var scenario = new Scenario();
        var before = scenario.vm.save();

        assertThatThrownBy(() -> scenario.vm.reload(
                        List.of(Source.of("extra.script", "cells[0] = 5;\ncells[1] = 1 / cells[1];"))))
                .isInstanceOf(ScriptTrap.class);

        assertThat(scenario.cells).containsExactly(5, 0);
        assertThat(scenario.vm.save()).isNotEqualTo(before);
        scenario.cells[0] = 0;
        assertThat(scenario.vm.save()).isEqualTo(before);
    }

    // SP3.

    /// Every method that changes the VM's modules or definitions throws when a host function calls it during
    /// phase 3 (SP3, S10), so that the journal covers every change; the reload then succeeds.
    @Test
    void noHostFunctionCanChangeTheModulesOrDefinitionsDuringTheReload() {
        var scenario = new Scenario();
        var vm = scenario.vm;
        var refusals = new ArrayList<String>();
        var save = SavedVm.parse(vm.save());
        List<Runnable> changes = List.of(
                () -> vm.load(Source.of("other.script", "var x = 1;")),
                () -> vm.loadAll(List.of(Source.of("other.script", "var x = 1;"))),
                () -> vm.install(modules.getFirst()),
                () -> vm.installReload(reload, Migration.DEFAULT),
                () -> vm.reload(List.of(Source.of("other.script", "var x = 1;"))),
                () -> vm.restore(save, modules),
                () -> vm.defineVariable("silver", ScriptType.I32, 1),
                () -> vm.defineReadOnlyVariable("copper", ScriptType.I32, 1),
                () -> vm.defineConstant("tin", ScriptType.I32, 1),
                () -> vm.defineFunction("dice", IntSupplier.class, () -> 1),
                () -> vm.defineFunction("coin", MethodHandles.constant(int.class, 1)),
                () -> vm.permitReplacement("roll", "user"),
                () -> vm.hostArray("cells").bind(1, (Object) new int[1]),
                () -> vm.hostArray("cells").setLength(0));
        scenario.probed = () -> {
            for (var change : changes) {
                refusals.add(refusalOf(change));
            }
            return 1;
        };

        scenario.reload();

        assertThat(refusals).hasSize(changes.size() * 2).containsOnly(LOCKED);
    }

    /// Returns the message of the [IllegalStateException] `change` throws, or `accepted` if it throws none.
    private static String refusalOf(Runnable change) {
        try {
            change.run();
            return "accepted";
        } catch (IllegalStateException exception) {
            return String.valueOf(exception.getMessage());
        }
    }

    // Helpers.

    /// Defines in `vm` what its host gives the scenario's modules: `keeper`, which keeps the functions they
    /// hand to Java, writable host variables, one of a Java type, which the round trip leaves alone, the host
    /// function `roll` they may replace, and the host function `probe`, which calls `probe`.
    private static void defineHost(Vm vm, CallbackFixtures.Keeper keeper, IntSupplier probe) {
        vm.defineReadOnlyVariable("host.keeper", ScriptType.of(CallbackFixtures.Keeper.class), keeper);
        vm.defineVariable("gold", ScriptType.I32, 1);
        vm.defineVariable("host.held", ScriptType.of(CallbackFixtures.Keeper.class), new CallbackFixtures.Keeper());
        vm.defineFunction("probe", IntSupplier.class, probe);
        vm.defineFunction("roll", IntUnaryOperator.class, sides -> sides);
    }

    /// Returns the number of changes the switch of the scenario's reload makes.
    private int changesOfTheReload() {
        var counting = new FaultAt(0);
        var scenario = new Scenario();
        RuntimeHooks.install(counting);
        try {
            scenario.reload();
        } finally {
            RuntimeHooks.remove();
        }
        return counting.reached;
    }

    /// Runs `reload`, which must throw a `type`, in `scenario`, then checks that the reload was rolled back, as
    /// the class comment says, once what the new initialisers printed is cleared (design 11.5), and that the
    /// scenario's reload then succeeds.
    private void assertRolledBack(
            Scenario scenario, ThrowingCallable reload, Class<? extends Throwable> type, String context) {
        var before = new Before(scenario.vm);

        assertThatThrownBy(reload).as(context).isInstanceOf(type);

        before.assertSameIn(scenario.vm);
        VmInvariants.check(scenario.vm);
        scenario.printed.clear();
        assertThat(scenario.exercise()).as(context).isEqualTo(exercised);
        scenario.probed = () -> 1;
        scenario.reload();
        assertThat(scenario.vm.save()).as("reloaded after " + context).isEqualTo(reloaded);
    }

    /// Returns the scenario's reload run with `hook` installed.
    private static ThrowingCallable failingAt(RuntimeHooks.Hook hook, Scenario scenario) {
        return () -> {
            RuntimeHooks.install(hook);
            try {
                scenario.reload();
            } finally {
                RuntimeHooks.remove();
            }
        };
    }

    private static void assertUnavailable(ThrowingCallable call) {
        assertThatThrownBy(call)
                .isInstanceOfSatisfying(
                        ScriptTrap.class, trap -> assertThat(trap.getMessage()).contains(UNAVAILABLE));
    }

    /// A VM with the scenario's modules installed and the handles of every kind its host took: `vm.function`
    /// handles, snippet handles (one taking a global path as a value), a cached `vm.evaluate` text,
    /// [GlobalVariable] handles, and functions Java holds, frozen copies among them.
    private final class Scenario {

        private final List<String> printed = new ArrayList<>();
        private final CallbackFixtures.Keeper keeper = new CallbackFixtures.Keeper();
        private final int[] cells = new int[2];
        private final Vm vm;

        /// What the host function `probe` does: what a test makes it run.
        private IntSupplier probed = () -> 1;

        private final IntSupplier bump;
        private final IntSupplier gone;
        private final IntSupplier run;
        private final IntSupplier twiceLevel;
        private final IntSupplier labelled;
        private final GlobalVariable level;
        private final GlobalVariable gold;

        Scenario() {
            vm = engine.newVm(printed::add);
            defineHost(vm, keeper, () -> probed.getAsInt());
            vm.hostArray("cells").bind(cells.length, (Object) cells);
            modules.forEach(vm::install);
            vm.permitReplacement("roll", "extra");
            vm.call("lib", "arm");
            vm.call("user", "arm");
            bump = vm.function("lib", "bump", IntSupplier.class);
            gone = vm.function("lib", "gone", IntSupplier.class);
            run = vm.function("user", "run", IntSupplier.class);
            twiceLevel = vm.snippet("twice(level)", IntSupplier.class);
            labelled = vm.snippet("let f = label;\nf().amount", IntSupplier.class);
            assertThat(vm.evaluate("twice(5)")).isEqualTo(10);
            level = vm.variable("level");
            gold = vm.variable("gold");
        }

        /// Calls every handle the host took, raises an event, draws a random number, and returns what each gave
        /// and what the VM printed, in order.
        List<String> exercise() {
            var results = new ArrayList<String>();
            results.add("bump " + bump.getAsInt());
            results.add("gone " + gone.getAsInt());
            results.add("run " + run.getAsInt());
            results.add("twice(level) " + twiceLevel.getAsInt());
            results.add("label " + labelled.getAsInt());
            results.add("evaluate " + vm.evaluate("twice(5)"));
            results.add("roll " + vm.evaluate("roll(2)"));
            results.add("level " + level.get());
            results.add("gold " + gold.get());
            results.add("check " + ((CallbackFixtures.IntCheck) keeper.at(1)).test(2));
            ((CallbackFixtures.Callback) keeper.at(0)).run();
            vm.raise("hit", 2);
            ((CallbackFixtures.Callback) keeper.at(2)).run();
            vm.raise("hit", 3);
            results.add("random " + vm.random().nextI32(1000));
            results.addAll(printed);
            return results;
        }

        List<Mismatch> reload() {
            return vm.installReload(reload, Migration.DEFAULT);
        }
    }

    /// What the host takes from the VM during a reload's phase 3, from a host function that the addition's
    /// initialiser calls once the replaced module's new version published.
    private static final class Taken {

        private int label;
        private IntSupplier twice = () -> 0;
        private IntSupplier fresh = () -> 0;
        private @Nullable GlobalVariable freshVariable;
        private IntSupplier bump = () -> 0;
        private IntSupplier added = () -> 0;

        void take(Vm vm) {
            label = (Integer) Objects.requireNonNull(vm.evaluate("label().amount"));
            assertThat(vm.evaluate("twice(4)")).isEqualTo(12);
            twice = vm.snippet("twice(4)", IntSupplier.class);
            fresh = vm.snippet("fresh", IntSupplier.class);
            freshVariable = vm.variable("fresh");
            bump = vm.function("lib", "bump", IntSupplier.class);
            added = vm.function("lib", "added", IntSupplier.class);
            vm.call("lib", "arm");
        }
    }

    /// Fails the reload at the `at`-th change of its switch, counting from 1, with `failure`; counts every
    /// change if `at` is 0.
    private static final class FaultAt implements RuntimeHooks.Hook {

        private final int at;
        private final Runnable failure;
        private int reached;

        FaultAt(int at) {
            this(at, () -> {
                throw new InjectedFault(at);
            });
        }

        FaultAt(int at, Runnable failure) {
            this.at = at;
            this.failure = failure;
        }

        @Override
        public void reached(String point) {
            if (point.equals(RuntimeHooks.RELOAD_SWITCH)) {
                reached++;
                if (reached == at) {
                    failure.run();
                }
            }
        }
    }

    /// The failure a test injects.
    private static final class InjectedFault extends RuntimeException {

        private static final long serialVersionUID = 1L;

        InjectedFault(int at) {
            super("injected at change " + at);
        }
    }

    /// What the scenario's VM is before a reload, to compare with after its rollback.
    private static final class Before {

        private final byte[] save;
        private final List<String> counts;
        private final VmInvariants.Slots slots;
        private final LinkageSnapshot linkage;

        Before(Vm vm) {
            save = vm.save();
            counts = VmInvariants.counts(vm);
            slots = VmInvariants.slotsOf(vm);
            linkage = LinkageSnapshot.of(vm);
        }

        /// Asserts that `vm` is as it was: its linkage, its save, its counts, and its invariants after a reload,
        /// the slots of before included.
        void assertSameIn(Vm vm) {
            linkage.assertSameIn(vm);
            assertThat(vm.save()).isEqualTo(save);
            assertThat(VmInvariants.counts(vm)).isEqualTo(counts);
            VmInvariants.checkAfterReload(vm, slots);
        }
    }
}
