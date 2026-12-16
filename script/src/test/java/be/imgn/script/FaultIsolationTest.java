package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import be.imgn.script.internal.runtime.VmInvariants;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntSupplier;
import java.util.function.IntUnaryOperator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.EnumSource;

/// Fault counts and disabled modules (milestone 8 design 11, FI1 to FI5, and the fault and disable rows of design
/// 16.3): a trap counted once where it first leaves script control, every way into a disabled module's code
/// trapping `module disabled`, its handlers skipped, and enabling restoring each way in.
@ParameterizedClass
@EnumSource(Metering.class)
class FaultIsolationTest {

    private static final String LIB = """
            export struct Coin {
                value: i32,

                fn doubled(self) -> i32 { return self.value * 2; }

                operator +(self, other: Coin) -> Coin { return Coin { value: self.value + other.value }; }

                fn toString(self) -> string { return "coin ${self.value}"; }
            }
            export global fn answer() -> i32 { return 42; }
            export fn boom() -> i32 { return 1 / 0; }
            export fn coin(value: i32) -> Coin { return Coin { value: value }; }
            export fn keepIn(stash: Stash) { stash.keep(fn() { print("lib callback"); }); }
            on tick(dt) { print("lib handler"); }
            """;

    private static final String USER = """
            import lib;
            var held = lib.answer;
            export fn viaImport() -> i32 { return lib.answer(); }
            export fn viaValue() -> i32 { return held(); }
            export fn viaMethod() -> i32 { return lib.coin(3).doubled(); }
            export fn viaOperator() -> i32 { return (lib.coin(1) + lib.coin(2)).value; }
            export fn viaTextForm() -> string { return string(lib.coin(4)); }
            export fn viaPath() -> i32 { return answer(); }
            export fn caught() -> i32 { return lib.boom(); }
            on tick(dt) { print("user handler"); }
            """;

    /// A library whose exports a caller can make spend its budget: a loop of `n` steps and a list of 10,000
    /// elements.
    private static final String WORKER = """
            export fn work(n: i32) -> i32 { var s = 0; var i = 0; while i < n { s += i; i += 1; } return s; }
            export fn fat() -> List<i32> { return List.filled(10000, 1); }
            """;

    /// The limits of the cases of shares: a budget of 20,000 steps.
    private static final ResourceLimits BUDGET = ResourceLimits.DEFAULT.withExecutionBudget(20_000);

    private final Metering metering;
    private final List<String> printed = new ArrayList<>();
    private final Engine engine;

    FaultIsolationTest(Metering metering) {
        this.metering = metering;
        engine = metering.builder()
                .declareEvent("tick", ScriptType.F32)
                .declareEvent("ping", ScriptType.F32)
                .declareClass(TransactionFixtures.Action.class)
                .declareClass(TransactionFixtures.Stash.class)
                .build();
    }

    // Counts (FI1, FI2).

    /// A trap leaving a host entry counts once against the module it names; nested entries and the dispatcher do
    /// not count it again.
    @Test
    void aTrapIsCountedOnceThroughNestedEntriesAndTheDispatcher() {
        var vm = newVm();
        vm.defineFunction(
                "again", IntSupplier.class, () -> vm.call("lib", "boom") instanceof Integer value ? value : 0);
        vm.load(Source.of("lib.script", LIB));
        vm.load(Source.of("outer.script", """
                export fn nest() -> i32 { return again(); }
                on tick(dt) { print(again()); }
                """));

        assertThatThrownBy(() -> vm.call("outer", "nest")).isInstanceOf(ScriptTrap.class);
        assertThat(vm.faultCount("lib")).isEqualTo(1);
        assertThat(vm.faultCount("outer")).isZero();

        assertThatThrownBy(() -> vm.raise("tick", 1f)).isInstanceOf(ScriptTrap.class);
        assertThat(vm.faultCount("lib")).isEqualTo(2);
        assertThat(vm.faultCount("outer")).isZero();

        var reported = new ArrayList<String>();
        vm.setEventTrapListener((path, trap) -> reported.add(path + ": " + trap.moduleName()));
        vm.raise("tick", 1f);
        assertThat(reported).containsExactly("tick: lib");
        assertThat(vm.faultCount("lib")).isEqualTo(3);
        VmInvariants.check(vm);
    }

    /// A JVM `Error` of a host function is not a trap and counts nothing; a `module disabled` trap counts against
    /// neither the disabled module nor its caller.
    @Test
    void anErrorAndAModuleDisabledTrapAreNotCounted() {
        var vm = newVm();
        vm.defineFunction("fail", IntUnaryOperator.class, _ -> {
            throw new InjectedError();
        });
        vm.load(Source.of("lib.script", LIB));
        vm.load(Source.of("user.script", USER + "export fn failing() -> i32 { return fail(1); }"));

        assertThatThrownBy(() -> vm.call("user", "failing")).isInstanceOf(InjectedError.class);
        vm.disableModule("lib");
        assertThatThrownBy(() -> vm.call("user", "viaImport")).isInstanceOf(ScriptTrap.class);

        assertThat(vm.faultCount("lib")).isZero();
        assertThat(vm.faultCount("user")).isZero();
    }

    /// A trap of an installed module caused by another module's initialiser counts against the installed one; the
    /// module whose installation failed has no count.
    @Test
    void aTrapDuringAFailedInstallationCountsAgainstTheInstalledModuleItNames() {
        var vm = newVm();
        vm.load(Source.of("lib.script", LIB));

        var trap = catchThrowableOfType(
                ScriptTrap.class, () -> vm.load(Source.of("user.script", "import lib;\nvar x = lib.boom();")));

        assertThat(trap.moduleName()).isEqualTo("lib");
        assertThat(vm.faultCount("lib")).isEqualTo(1);
        assertThatThrownBy(() -> vm.faultCount("user"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("no module named 'user' is installed");
        VmInvariants.check(vm);
    }

    /// A reload keeps the counts of the modules it keeps; a restore goes into a new VM, whose counts start at 0.
    @Test
    void aReloadKeepsCountsAndARestoredVmStartsAtZero() {
        var vm = newVm();
        vm.load(Source.of("lib.script", LIB));
        assertThatThrownBy(() -> vm.call("lib", "boom")).isInstanceOf(ScriptTrap.class);

        vm.reload(List.of(Source.of("lib.script", LIB + "export fn more() -> i32 { return 1; }")));
        assertThat(vm.faultCount("lib")).isEqualTo(1);

        var restored = newVm();
        restored.restore(SavedVm.parse(vm.save()), engine.compileAll(List.of(libSource()), restored.definitions()));
        assertThat(restored.faultCount("lib")).isZero();
        VmInvariants.check(vm);
        VmInvariants.check(restored);
    }

    // Every way in (FI3, FI4).

    /// Each way into a disabled module's code traps `module disabled`, naming it: the host's call and handle,
    /// another module's import, function value, method, operator and text form, a published path, a snippet and a
    /// Java callback; its handlers are skipped. Enabling restores each, and both are idempotent.
    @Test
    void everyWayInTrapsWhileDisabledAndWorksAgainOnceEnabled() {
        var vm = newVm();
        var stash = new TransactionFixtures.Stash();
        vm.load(Source.of("lib.script", LIB));
        vm.load(Source.of("user.script", USER));
        vm.call("lib", "keepIn", stash);
        var handle = vm.function("lib", "answer", IntSupplier.class);

        vm.disableModule("lib");
        vm.disableModule("lib");

        assertThat(vm.isModuleEnabled("lib")).isFalse();
        assertDisabled(() -> vm.call("lib", "answer"));
        assertDisabled(() -> assertThat(handle.getAsInt()).isEqualTo(42));
        for (var function : List.of("viaImport", "viaValue", "viaMethod", "viaOperator", "viaTextForm", "viaPath")) {
            assertDisabled(() -> vm.call("user", function));
        }
        assertDisabled(() -> vm.evaluate("answer()"));
        assertDisabled(() -> stash.run(0));
        vm.raise("tick", 1f);
        assertThat(printed).containsExactly("user handler");
        VmInvariants.check(vm);

        vm.enableModule("lib");
        vm.enableModule("lib");

        assertThat(vm.isModuleEnabled("lib")).isTrue();
        assertThat(vm.call("lib", "answer")).isEqualTo(42);
        assertThat(handle.getAsInt()).isEqualTo(42);
        assertThat(vm.call("user", "viaImport")).isEqualTo(42);
        assertThat(vm.call("user", "viaValue")).isEqualTo(42);
        assertThat(vm.call("user", "viaMethod")).isEqualTo(6);
        assertThat(vm.call("user", "viaOperator")).isEqualTo(3);
        assertThat(vm.call("user", "viaTextForm")).isEqualTo("coin 4");
        assertThat(vm.call("user", "viaPath")).isEqualTo(42);
        assertThat(vm.evaluate("answer()")).isEqualTo(42);
        stash.run(0);
        vm.raise("tick", 1f);
        assertThat(printed).containsExactly("user handler", "lib callback", "lib handler", "user handler");
        VmInvariants.check(vm);
    }

    /// An importer installed after its import was disabled gets the import's call sites and function values
    /// trapping, as those of the importers before the disabling: its calls, values, methods, operators and text
    /// forms trap `module disabled`; enabling restores them.
    @Test
    void anImporterInstalledWhileItsImportIsDisabledTraps() {
        var vm = newVm();
        vm.load(Source.of("lib.script", LIB));
        vm.disableModule("lib");

        vm.load(Source.of("user.script", USER));

        assertImportsTrapThenWorkOnceEnabled(vm);
    }

    /// A reload of an importer while its import is disabled gets the import's call sites and function values
    /// trapping, also those no unit had made before; enabling restores them.
    @Test
    void anImporterReloadedWhileItsImportIsDisabledTraps() {
        var vm = newVm();
        vm.load(Source.of("lib.script", LIB));
        vm.load(Source.of("user.script", "import lib;\nexport fn one() -> i32 { return 1; }\n"));
        vm.disableModule("lib");

        vm.reload(List.of(Source.of("user.script", USER)));

        assertImportsTrapThenWorkOnceEnabled(vm);
    }

    private void assertImportsTrapThenWorkOnceEnabled(Vm vm) {
        for (var function : List.of("viaImport", "viaValue", "viaMethod", "viaOperator", "viaTextForm", "viaPath")) {
            assertDisabled(() -> vm.call("user", function));
        }
        VmInvariants.check(vm);

        vm.enableModule("lib");

        assertThat(vm.call("user", "viaImport")).isEqualTo(42);
        assertThat(vm.call("user", "viaValue")).isEqualTo(42);
        assertThat(vm.call("user", "viaMethod")).isEqualTo(6);
        assertThat(vm.call("user", "viaOperator")).isEqualTo(3);
        assertThat(vm.call("user", "viaTextForm")).isEqualTo("coin 4");
        assertThat(vm.call("user", "viaPath")).isEqualTo(42);
        VmInvariants.check(vm);
    }

    /// A disabled module's variables stay data that others read, and a value of its type stays a value: its fields
    /// read, and equality, which is field-wise and never its code.
    @Test
    void aDisabledModulesDataStaysReadable() {
        var vm = newVm();
        vm.load(Source.of("lib.script", LIB + "export global var level = 5;"));
        vm.load(Source.of(
                "user.script",
                USER + "export fn same() -> bool { return lib.Coin { value: 1 } == lib.Coin { value: 1 }; }"));

        vm.disableModule("lib");

        assertThat(vm.evaluate("level")).isEqualTo(5);
        assertThat(vm.call("user", "same")).isEqualTo(true);
    }

    /// A host function that disables the module it is called from: the module's running frame finishes, and its
    /// next call traps.
    @Test
    void aModuleDisabledDuringItsOwnCallFinishesItsRunningFrames() {
        var vm = newVm();
        vm.defineFunction("cut", Runnable.class, () -> vm.disableModule("m"));
        vm.load(Source.of("m.script", """
                export fn run() { print("before"); cut(); print("after"); }
                """));

        vm.call("m", "run");

        assertThat(printed).containsExactly("before", "after");
        assertDisabled(() -> vm.call("m", "run"));
        VmInvariants.check(vm);
    }

    /// A handler is skipped when its subscribing module or its function's module is disabled; a `module disabled`
    /// trap raised inside an enabled handler is a handler trap, reported to the listener, and the dispatch goes on.
    @Test
    void handlersAreSkippedByEitherModuleAndAModuleDisabledTrapIsAHandlerTrap() {
        var vm = newVm();
        vm.load(Source.of("lib.script", "export fn heard(dt: f32) { print(\"lib heard\"); }\nexport fn f() {}"));
        vm.load(Source.of("listener.script", """
                import lib;
                var subscription = events.tick.subscribe(lib.heard);
                on tick(dt) { lib.f(); }
                on tick(dt) { print("listener"); }
                """));
        var reported = new ArrayList<String>();
        vm.setEventTrapListener((path, trap) -> reported.add(path + ": " + trap.getMessage()));

        vm.disableModule("lib");
        vm.raise("tick", 1f);

        assertThat(printed).containsExactly("listener");
        assertThat(reported).containsExactly("tick: module disabled");
        assertThat(vm.faultCount("listener")).isZero();

        printed.clear();
        vm.enableModule("lib");
        vm.disableModule("listener");
        vm.raise("tick", 1f);
        assertThat(printed).isEmpty();
        VmInvariants.check(vm);
    }

    /// A module disabled by the listener mid-dispatch: its later handlers are neither called nor reported, also
    /// when the listener then makes a VM call that traps (a nested abandon).
    @Test
    void aModuleDisabledByTheListenerMidDispatchIsSkippedFromThen() {
        var vm = newVm();
        vm.load(Source.of("lib.script", LIB));
        vm.load(Source.of("a.script", "on tick(dt) { print(1 / 0); }"));
        vm.load(Source.of("b.script", """
                on tick(dt) { print("b1"); }
                on tick(dt) { print(1 / 0); }
                """));
        var reported = new ArrayList<String>();
        vm.setEventTrapListener((path, trap) -> {
            reported.add(trap.moduleName());
            vm.disableModule("b");
            assertThatThrownBy(() -> vm.call("lib", "boom")).isInstanceOf(ScriptTrap.class);
        });

        vm.raise("tick", 1f);

        assertThat(printed).containsExactly("lib handler");
        assertThat(reported).containsExactly("a");
        assertThat(vm.faultCount("a")).isEqualTo(1);
        assertThat(vm.faultCount("lib")).isEqualTo(1);
        assertThat(vm.faultCount("b")).isZero();
        VmInvariants.check(vm);
    }

    /// A disabled module cannot be reloaded; reloading other modules keeps it disabled.
    @Test
    void aDisabledModuleIsNotReloadedAndStaysDisabled() {
        var vm = newVm();
        vm.load(Source.of("lib.script", LIB));
        vm.load(Source.of("other.script", "export fn one() -> i32 { return 1; }"));
        vm.disableModule("lib");

        assertThatThrownBy(() -> vm.reload(List.of(libSource())))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("enable the module before reloading it");
        vm.reload(List.of(Source.of("other.script", "export fn one() -> i32 { return 2; }")));

        assertThat(vm.isModuleEnabled("lib")).isFalse();
        assertDisabled(() -> vm.call("lib", "answer"));
        assertThat(vm.call("other", "one")).isEqualTo(2);
        VmInvariants.check(vm);
    }

    /// The four methods refuse an unknown module.
    @Test
    void anUnknownModuleIsRefused() {
        var vm = newVm();

        for (var call : List.<Runnable>of(
                () -> vm.faultCount("nope"),
                () -> vm.disableModule("nope"),
                () -> vm.enableModule("nope"),
                () -> vm.isModuleEnabled("nope"))) {
            assertThatThrownBy(call::run)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("no module named 'nope' is installed");
        }
    }

    // Dispatch (design ED1 to ED6, the dispatch cases of 16.3).

    /// A host raise where one module exhausts its share: its later handlers are skipped, it is counted once, and
    /// the other modules' handlers run on shares of their own (R1-S8).
    @Test
    void aGreedyModuleOfAHostRaiseSpendsOnlyItsOwnShare() {
        assumeMetered();
        var vm = newVm(BUDGET);
        vm.load(Source.of("greedy.script", """
                on tick(dt) { var i = 0; while true { i += 1; } }
                on tick(dt) { print("greedy again"); }
                """));
        vm.load(Source.of("calm.script", "on tick(dt) { var i = 0; while i < 5000 { i += 1; } print(\"calm\"); }"));
        var reported = listen(vm);

        vm.raise("tick", 1f);

        assertThat(printed).containsExactly("calm");
        assertThat(reported).containsExactly("greedy: execution budget exceeded (limit 20000 steps)");
        assertThat(vm.faultCount("greedy")).isEqualTo(1);
        assertThat(vm.faultCount("calm")).isZero();
        VmInvariants.check(vm);
    }

    /// A caller that loops into a library until the call's execution budget, then its allocation budget, runs out
    /// in the library's code: each trap names the library as the module whose code ran, and counts against the
    /// caller, the budget's owner (TR2, FI1).
    @Test
    void aBudgetTrapInALibraryCountsAgainstTheBudgetsOwner() {
        assumeMetered();
        var vm = newVm(BUDGET.withAllocationBudget(1 << 20));
        vm.load(Source.of("shared.script", WORKER));
        vm.load(Source.of("evil.script", """
                import shared;
                export fn spin() { while true { shared.work(100); } }
                export fn hog() { var i = 0; while i < 1000 { shared.fat(); i += 1; } }
                """));

        var spun = catchThrowableOfType(ScriptTrap.class, () -> vm.call("evil", "spin"));
        assertThat(spun.kind()).isEqualTo(TrapKind.EXECUTION_BUDGET_EXCEEDED);
        assertThat(spun.moduleName()).isEqualTo("shared");
        assertThat(spun.budgetOwner()).contains("evil");
        assertThat(vm.faultCount("evil")).isEqualTo(1);
        assertThat(vm.faultCount("shared")).isZero();

        vm.setLimits(ResourceLimits.DEFAULT.withAllocationBudget(1 << 20));
        var hogged = catchThrowableOfType(ScriptTrap.class, () -> vm.call("evil", "hog"));
        assertThat(hogged.kind()).isEqualTo(TrapKind.ALLOCATION_BUDGET_EXCEEDED);
        assertThat(hogged.moduleName()).isEqualTo("shared");
        assertThat(hogged.budgetOwner()).contains("evil");
        assertThat(vm.faultCount("evil")).isEqualTo(2);
        assertThat(vm.faultCount("shared")).isZero();
        VmInvariants.check(vm);
    }

    /// A host raise whose handler loops into a library until the handler's share runs out in the library's code:
    /// the listener sees the library as the module whose code ran, and the trap counts against the handler's
    /// module, the share's owner (TR2, FI1).
    @Test
    void aHandlersBudgetTrapInALibraryCountsAgainstTheSharesOwner() {
        assumeMetered();
        var vm = newVm(BUDGET);
        vm.load(Source.of("shared.script", WORKER));
        vm.load(Source.of("evil.script", "import shared;\non tick(dt) { while true { shared.work(100); } }"));
        var owners = new ArrayList<String>();
        vm.setEventTrapListener((_, trap) ->
                owners.add(trap.moduleName() + " for " + trap.budgetOwner().orElse("")));

        vm.raise("tick", 1f);

        assertThat(owners).containsExactly("shared for evil");
        assertThat(vm.faultCount("evil")).isEqualTo(1);
        assertThat(vm.faultCount("shared")).isZero();
        VmInvariants.check(vm);
    }

    /// A handler of an event that a library's handler raises from script code runs on the library's share (ED5):
    /// when it exhausts that share, looping in its own code or in the library's, or fills the VM, the trap counts
    /// against the handler's module, not against the raiser (FI1).
    @Test
    void aScriptRaisesHandlerIsCountedForTheRaisersShareItSpends() {
        assumeMetered();
        var handlers = List.of("while true {}", "while true { shared.work(100); }", "while true { keep.add(1); }");
        for (var handler : handlers) {
            var vm = newVm(BUDGET);
            vm.load(Source.of("shared.script", WORKER + "on tick(dt) { events.ping.raise(1.0); }"));
            vm.load(Source.of("evil.script", """
                    import shared;
                    var keep: List<i32> = [];
                    on ping(x) { %s }
                    """.formatted(handler)));
            if (handler.contains("keep")) {
                vm.setLimits(ResourceLimits.DEFAULT.withMaxVmSize(vm.size() + 4096));
            }
            var reported = listen(vm);

            vm.raise("tick", 1f);

            assertThat(reported).as(handler).hasSize(1);
            assertThat(vm.faultCount("evil")).as(handler).isEqualTo(1);
            assertThat(vm.faultCount("shared")).as(handler).isZero();
            VmInvariants.check(vm);
        }
    }

    /// A module subscribing, through two libraries, lambdas of its own that loop: they run on the module's one
    /// share, keyed by the module of their function, not by the libraries, whose own handlers run (RT-S1).
    @Test
    void lambdasSubscribedThroughLibrariesShareTheirModulesOneShare() {
        assumeMetered();
        var vm = newVm(BUDGET);
        for (var library : List.of("first", "second")) {
            vm.load(Source.of(library + ".script", """
                    var subscriptions: List<Subscription> = [];
                    export fn onTick(handler: fn(f32)) { subscriptions.add(events.tick.subscribe(handler)); }
                    on tick(dt) { print("%s"); }
                    """.formatted(library)));
        }
        vm.load(Source.of("greedy.script", """
                import first;
                import second;
                first.onTick(fn(dt: f32) { var i = 0; while true { i += 1; } });
                second.onTick(fn(dt: f32) { var i = 0; while true { i += 1; } });
                """));
        var reported = listen(vm);

        vm.raise("tick", 1f);

        assertThat(printed).containsExactly("first", "second");
        assertThat(reported).containsExactly("greedy: execution budget exceeded (limit 20000 steps)");
        assertThat(vm.faultCount("greedy")).isEqualTo(1);
        VmInvariants.check(vm);
    }

    /// A module whose ninth handler would trap: eight traps are reported, its later handlers skipped, the other
    /// modules' run, in both modes (RT-B1).
    @Test
    void aModulesNinthTrapIsNeverReached() {
        var vm = newVm();
        vm.load(Source.of(
                "noisy.script", "on tick(dt) { print(1 / 0); }\n".repeat(9) + "on tick(dt) { print(\"noisy\"); }"));
        vm.load(Source.of("calm.script", "on tick(dt) { print(\"calm\"); }"));
        var reported = listen(vm);

        vm.raise("tick", 1f);
        vm.evaluate("events.tick.raise(1.0)");

        assertThat(reported).hasSize(16).allMatch(report -> report.equals("noisy: integer division by zero"));
        assertThat(printed).containsExactly("calm", "calm");
        assertThat(vm.faultCount("noisy")).isEqualTo(16);
        VmInvariants.check(vm);
    }

    /// Handlers that subscribe, which replaces the entries the dispatch loops over, before they trap: each trap is
    /// still counted toward the module's allowance, so that its ninth handler is never reached.
    @Test
    void handlersThatSubscribeBeforeTrappingStillSpendTheAllowance() {
        var vm = newVm();
        vm.load(Source.of(
                "churn.script",
                "on tick(dt) { events.tick.subscribe(fn(x: f32) {}); print(1 / 0); }\n".repeat(9)
                        + "on tick(dt) { print(\"churn\"); }"));
        var reported = listen(vm);

        vm.raise("tick", 1f);

        assertThat(reported).hasSize(8).allMatch(report -> report.equals("churn: integer division by zero"));
        assertThat(printed).isEmpty();
        VmInvariants.check(vm);
    }

    /// A subscription whose handler cancels it, then traps: the trap names its subscriber.
    @Test
    void aHandlerThatCancelsItsOwnSubscriptionThenTrapsIsNamed() {
        var vm = newVm();
        vm.load(Source.of("selfish.script", """
                var own = events.tick.subscribe(fn(dt: f32) {});
                export global fn arm() {
                    own.cancel();
                    own = events.tick.subscribe(fn(dt: f32) { own.cancel(); print(1 / 0); });
                }
                """));
        vm.call("selfish", "arm");

        var trap = catchThrowableOfType(ScriptTrap.class, () -> vm.raise("tick", 1f));

        assertThat(trap.subscriber()).contains("selfish");
        assertThat(vm.faultCount("selfish")).isEqualTo(1);
        VmInvariants.check(vm);
    }

    /// A handler that subscribes and raises its own event, whose nested dispatch runs every handler, then traps:
    /// each trap names the subscriber of the handler that threw it, in the nested dispatch and after it.
    @Test
    void aNestedRaiseOfTheSameEventKeepsTheOuterHandlerNamed() {
        var vm = newVm();
        vm.load(Source.of("nest.script", """
                on tick(dt) {
                    if dt > 0.5 {
                        events.tick.subscribe(fn(x: f32) {});
                        events.tick.raise(0.0);
                    }
                    print(1 / 0);
                }
                """));
        vm.load(Source.of("other.script", "on tick(dt) { print(1 / 0); }"));
        var subscribers = new ArrayList<String>();
        vm.setEventTrapListener((_, trap) -> subscribers.add(trap.subscriber().orElse("none")));

        vm.raise("tick", 1f);

        assertThat(subscribers).containsExactly("nest", "other", "nest", "other");
        VmInvariants.check(vm);
    }

    /// 100 trapping handlers of 20 modules without a listener: the raise throws the first trap, with 63 later ones
    /// suppressed and the other 36 counted in `omittedTraps()` (ED4).
    @Test
    void aDispatchKeepsAtMost64Traps() {
        var vm = newVm();
        for (var module = 0; module < 20; module++) {
            vm.load(Source.of("m" + module + ".script", "on tick(dt) { print(1 / 0); }\n".repeat(5)));
        }

        var trap = catchThrowableOfType(ScriptTrap.class, () -> vm.raise("tick", 1f));

        assertThat(trap.moduleName()).isEqualTo("m0");
        assertThat(trap.subscriber()).contains("m0");
        assertThat(trap.getSuppressed()).hasSize(63);
        assertThat(trap.omittedTraps()).isEqualTo(36);
        VmInvariants.check(vm);
    }

    /// A script raise in a loop inside a host raise's handler, and a host raise by a host function inside a
    /// handler, spend the handler's module's one share: the module is stopped once, the others run (RT-S2).
    @Test
    void raisesInsideAHandlerShareItsModulesShare() {
        assumeMetered();
        var vm = newVm(BUDGET);
        vm.defineFunction("hostRaise", Runnable.class, () -> vm.raise("ping", 1f));
        vm.load(Source.of("raiser.script", """
                on tick(dt) { while true { events.ping.raise(1.0); } }
                on tick(dt) { while true { hostRaise(); } }
                """));
        vm.load(Source.of("listener.script", """
                var count = 0;
                on ping(x) { count += 1; }
                export fn heard() -> i32 { return count; }
                """));
        vm.load(Source.of("calm.script", "on tick(dt) { print(\"calm\"); }"));
        var reported = listen(vm);

        vm.raise("tick", 1f);

        assertThat(printed).containsExactly("calm");
        assertThat(reported).containsExactly("raiser: execution budget exceeded (limit 20000 steps)");
        assertThat((Integer) vm.call("listener", "heard")).isPositive();
        VmInvariants.check(vm);
    }

    /// The listener runs on a share of its own (ED6): after an exhaustion, it calls a logging module without a
    /// trap; a listener that loops in script code exhausts only that share, which its later calls in the same raise
    /// find spent, and the dispatch goes on (RT-S4).
    @Test
    void theListenerHasAShareOfItsOwn() {
        assumeMetered();
        var vm = newVm(BUDGET);
        vm.load(Source.of("log.script", """
                var lines = 0;
                export fn note() -> i32 { var i = 0; while i < 1000 { i += 1; } lines += 1; return lines; }
                export fn spin() { while true {} }
                """));
        vm.load(Source.of("greedy.script", "on tick(dt) { while true {} }\non tick(dt) { print(1 / 0); }"));
        vm.load(Source.of("other.script", "on tick(dt) { while true {} }"));
        vm.load(Source.of("calm.script", "on tick(dt) { print(\"calm\"); }"));
        var outcomes = new ArrayList<String>();
        vm.setEventTrapListener((_, trap) -> {
            outcomes.add(trap.moduleName());
            try {
                outcomes.add("noted " + vm.call("log", "note"));
                vm.call("log", "spin");
            } catch (ScriptTrap spun) {
                outcomes.add(spun.getMessage());
            }
        });

        vm.raise("tick", 1f);

        assertThat(outcomes)
                .containsExactly(
                        "greedy",
                        "noted 1",
                        "execution budget exceeded (limit 20000 steps)",
                        "other",
                        "execution budget exceeded (limit 20000 steps)");
        assertThat(printed).containsExactly("calm");
        assertThat(vm.faultCount("log")).isEqualTo(2);
        VmInvariants.check(vm);
    }

    /// A script raise whose handlers trap before one exhausts the share: the budget trap leaves the raise at once,
    /// with the dispatch's first trap and its suppressed one attached, and the later handlers do not run (ED5,
    /// R2-S2, RT-S5).
    @Test
    void aScriptRaisesBudgetTrapLeavesWithTheEarlierTraps() {
        assumeMetered();
        var vm = newVm(ResourceLimits.DEFAULT.withExecutionBudget(100_000));
        vm.load(Source.of("handlers.script", """
                on tick(dt) { print(1 / 0); }
                on tick(dt) { print([1][3]); }
                on tick(dt) { while true {} }
                on tick(dt) { print("never"); }
                export fn go() { events.tick.raise(1.0); }
                """));

        var trap = catchThrowableOfType(ScriptTrap.class, () -> vm.call("handlers", "go"));

        assertThat(trap.kind()).isEqualTo(TrapKind.EXECUTION_BUDGET_EXCEEDED);
        assertThat(trap.getSuppressed()).hasSize(1);
        var first = (ScriptTrap) trap.getSuppressed()[0];
        assertThat(first.kind()).isEqualTo(TrapKind.INTEGER_DIVISION_BY_ZERO);
        assertThat(first.getSuppressed()).hasSize(1);
        assertThat(printed).isEmpty();
        VmInvariants.check(vm);
    }

    /// A `module disabled` trap from inside a handler is charged as any handler trap: 8,192 steps, so that two of
    /// them spend a script raise's budget of 10,000 steps (ED3 with ED4, P1-M8).
    @Test
    void aModuleDisabledTrapInAHandlerIsCharged() {
        assumeMetered();
        var vm = newVm(ResourceLimits.DEFAULT.withExecutionBudget(10_000));
        vm.load(Source.of("lib.script", LIB));
        vm.load(Source.of("caller.script", """
                import lib;
                on tick(dt) { print(lib.answer()); }
                on tick(dt) { print(lib.answer()); }
                export fn go() { events.tick.raise(1.0); }
                """));
        vm.disableModule("lib");

        var trap = catchThrowableOfType(ScriptTrap.class, () -> vm.call("caller", "go"));

        assertThat(trap.kind()).isEqualTo(TrapKind.EXECUTION_BUDGET_EXCEEDED);
        assertThat(((ScriptTrap) trap.getSuppressed()[0]).kind()).isEqualTo(TrapKind.MODULE_DISABLED);
        VmInvariants.check(vm);
    }

    /// 65,536 looping handlers of one module and host raises under 5,000,000 steps: each raise stops the module at
    /// its first handler's exhausted share and skips the others, so every raise ends (R2-B1).
    @Test
    void aSubscribeStormEndsEachHostRaise() {
        assumeMetered();
        var vm = newVm();
        vm.load(Source.of("storm.script", """
                var subscriptions: List<Subscription> = [];
                export fn subscribeAll() {
                    var i = 0;
                    while i < 65536 {
                        subscriptions.add(events.tick.subscribe(fn(dt: f32) { while true {} }));
                        i += 1;
                    }
                }
                """));
        vm.call("storm", "subscribeAll");
        vm.setLimits(ResourceLimits.DEFAULT.withExecutionBudget(5_000_000));
        var reported = listen(vm);

        vm.raise("tick", 1f);
        vm.raise("tick", 2f);

        assertThat(reported)
                .containsExactly(
                        "storm: execution budget exceeded (limit 5000000 steps)",
                        "storm: execution budget exceeded (limit 5000000 steps)");
        assertThat(vm.faultCount("storm")).isEqualTo(2);
        VmInvariants.check(vm);
    }

    private void assumeMetered() {
        assumeTrue(metering == Metering.METERED, "shares and charges exist in a metered engine only");
    }

    /// Sets a listener on `vm` that notes each trap as `module: message`, and returns the notes.
    private static List<String> listen(Vm vm) {
        var reported = new ArrayList<String>();
        vm.setEventTrapListener((_, trap) -> reported.add(trap.moduleName() + ": " + trap.getMessage()));
        return reported;
    }

    private static void assertDisabled(Runnable call) {
        var trap = catchThrowableOfType(ScriptTrap.class, call::run);
        assertThat(trap).as("a call of the disabled module").isNotNull();
        assertThat(trap.kind()).isEqualTo(TrapKind.MODULE_DISABLED);
        assertThat(trap.getMessage()).isEqualTo("module disabled");
    }

    private static Source libSource() {
        return Source.of("lib.script", LIB);
    }

    private Vm newVm() {
        var vm = engine.newVm(printed::add);
        if (metering == Metering.METERED) {
            vm.setLimits(ResourceLimits.NONE);
        }
        return vm;
    }

    private Vm newVm(ResourceLimits limits) {
        var vm = engine.newVm(printed::add);
        vm.setLimits(limits);
        return vm;
    }

    private static final class InjectedError extends Error {

        private static final long serialVersionUID = 1L;

        InjectedError() {
            super("injected");
        }
    }
}
