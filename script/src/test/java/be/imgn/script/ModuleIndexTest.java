package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.internal.runtime.VmInvariants;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.EnumSource;

/// Module indices (milestone 8 design ED1, plan refinement 17): one per installation, never given twice; a retired
/// or unavailable slot carries [be.imgn.script.internal.runtime.support.ModuleIndex#NONE] and its trap counts
/// against the module that subscribed it; a path's holder follows its publisher of the moment. [VmInvariants] checks
/// each slot's and holder's index after every change.
@ParameterizedClass
@EnumSource(Metering.class)
class ModuleIndexTest {

    /// `lib` hands its private function `f` to `x`, which subscribes it eight times.
    private static final String LIB = """
            import x;
            fn f(dt: f32) { print("f"); }
            export fn register() {
                for i in 0..8 {
                    x.hold(f);
                }
            }
            on tick(dt) { print("lib own"); }
            """;

    private static final String X = """
            var subscriptions: List<Subscription> = [];
            export fn hold(handler: fn(f32)) { subscriptions.add(events.tick.subscribe(handler)); }
            """;

    private final Metering metering;
    private final List<String> printed = new ArrayList<>();
    private final List<String> reported = new ArrayList<>();
    private final Engine engine;

    ModuleIndexTest(Metering metering) {
        this.metering = metering;
        engine = metering.builder().declareEvent("tick", ScriptType.F32).build();
    }

    /// `lib` reloaded without `f`, its eight subscriptions `unavailable`, then a new module installed: the eight
    /// `function unavailable` traps count against `x`, which subscribed them, not against `lib` or the new module,
    /// and `lib`'s own handler still runs (P3-S1a).
    @Test
    void anUnavailableHandlersTrapCountsAgainstItsSubscriber() {
        var vm = newVm();
        vm.load(Source.of("x.script", X));
        vm.load(Source.of("lib.script", LIB));
        vm.call("lib", "register");

        vm.reload(
                List.of(Source.of(
                        "lib.script",
                        LIB.replace("fn f(dt: f32) { print(\"f\"); }", "").replace("x.hold(f);", ""))),
                _ -> Resolution.unavailable());
        VmInvariants.check(vm);
        vm.load(Source.of("fresh.script", "on tick(dt) { print(\"fresh\"); }"));
        vm.raise("tick", 1f);

        assertThat(printed).containsExactly("lib own", "fresh");
        assertThat(reported).hasSize(8).allMatch(report -> report.equals("function unavailable"));
        assertThat(vm.faultCount("x")).isEqualTo(8);
        assertThat(vm.faultCount("lib")).isZero();
        assertThat(vm.faultCount("fresh")).isZero();
        VmInvariants.check(vm);
    }

    /// A save restored with `lib` dropped and its functions `unavailable`, then a new module named `lib`: `x`'s
    /// traps count against `x`, and the new `lib` starts with its own index and no count (P3-S1b).
    @Test
    void aModuleInstalledUnderADroppedModulesNameGetsItsOwnIndex() {
        var vm = newVm();
        vm.load(Source.of("x.script", X));
        vm.load(Source.of("lib.script", LIB));
        vm.call("lib", "register");
        var bytes = vm.save();

        var restored = newVm();
        restored.restore(
                SavedVm.parse(bytes),
                engine.compileAll(List.of(Source.of("x.script", X)), restored.definitions()),
                mismatch -> mismatch instanceof Mismatch.ModuleMissing ? Resolution.drop() : Resolution.unavailable());
        restored.load(Source.of("lib.script", "on tick(dt) { print(\"new lib\"); }"));
        VmInvariants.check(restored);
        restored.raise("tick", 1f);

        assertThat(printed).containsExactly("new lib");
        assertThat(restored.faultCount("x")).isEqualTo(8);
        assertThat(restored.faultCount("lib")).isZero();
        VmInvariants.check(restored);
    }

    /// A module renamed by a restore, then a new module under the old name: two distinct indices, each module's
    /// faults its own.
    @Test
    void aRenamedModuleAndANewModuleUnderItsOldNameHaveDistinctIndices() {
        var vm = newVm();
        vm.load(Source.of("old.script", "export fn boom() -> i32 { return 1 / 0; }"));
        var bytes = vm.save();

        var restored = newVm();
        restored.restore(
                SavedVm.parse(bytes),
                engine.compileAll(
                        List.of(Source.of("moved.script", "export fn boom() -> i32 { return 1 / 0; }")),
                        restored.definitions()),
                _ -> Resolution.rename("moved"));
        assertThatThrownBy(() -> restored.call("moved", "boom")).isInstanceOf(ScriptTrap.class);
        restored.load(Source.of("old.script", "export fn fine() -> i32 { return 1; }"));

        assertThat(restored.faultCount("moved")).isEqualTo(1);
        assertThat(restored.faultCount("old")).isZero();
        VmInvariants.check(restored);
    }

    /// A restore refused in phase 1, then an installation: the VM works, and no index is given twice (P3-S2).
    @Test
    void aRefusedRestoreLeavesTheIndicesUnrepeated() {
        var vm = newVm();
        vm.load(Source.of("x.script", X));
        var bytes = vm.save();

        var restored = newVm();
        assertThatThrownBy(() -> restored.restore(
                        SavedVm.parse(bytes),
                        engine.compileAll(
                                List.of(Source.of("x.script", "var subscriptions = 1;")), restored.definitions()),
                        _ -> Resolution.fail()))
                .isInstanceOf(StateMismatchException.class);
        restored.load(Source.of("x.script", X));
        restored.load(Source.of("y.script", "on tick(dt) { print(\"y\"); }"));
        restored.raise("tick", 1f);

        assertThat(printed).containsExactly("y");
        VmInvariants.check(restored);
    }

    /// A module whose installation fails, after handing a function to a subscription its failure undoes, takes an
    /// index no later module gets: the later module starts with no count, whatever the failed one's trap counted.
    @Test
    void aFailedInstallationsIndexIsNotGivenAgain() {
        var vm = newVm();
        vm.load(Source.of("x.script", X));

        assertThatThrownBy(() -> vm.load(Source.of("broken.script", """
                        import x;
                        fn heard(dt: f32) { print("broken"); }
                        fn hand() -> i32 { x.hold(heard); return 1 / 0; }
                        var boom = hand();
                        """))).isInstanceOf(ScriptTrap.class);
        vm.load(Source.of("fresh.script", "on tick(dt) { print(1 / 0); }"));
        vm.raise("tick", 1f);

        assertThat(vm.faultCount("fresh")).isEqualTo(1);
        assertThat(vm.faultCount("x")).isZero();
        assertThat(reported).containsExactly("integer division by zero");
        VmInvariants.check(vm);
    }

    /// A rebind by a reload that then rolls back: the slot is its module's again, with its index.
    @Test
    void aRolledBackRebindRestoresTheSlotsIndex() {
        var vm = newVm();
        vm.load(Source.of("x.script", X));
        vm.load(Source.of("other.script", "export fn g(dt: f32) { print(\"g\"); }"));
        vm.load(Source.of("lib.script", LIB));
        vm.call("lib", "register");
        var changed = LIB.replace("fn f(dt: f32) { print(\"f\"); }", "var bad = [1][3];")
                .replace("x.hold(f);", "");

        assertThatThrownBy(() ->
                        vm.reload(List.of(Source.of("lib.script", changed)), _ -> Resolution.rebind("other", "g")))
                .isInstanceOf(ScriptTrap.class);
        VmInvariants.check(vm);
        vm.raise("tick", 1f);

        assertThat(printed).containsExactly("f", "f", "f", "f", "f", "f", "f", "f", "lib own");
        assertThat(reported).isEmpty();
        VmInvariants.check(vm);
    }

    /// A handler that holds a published path runs the path's publisher of the moment: after a replacement, a
    /// reload and a rolled-back reload, also for a path subscribed after the publication changed (P1-S2, P2-S6).
    @Test
    void aPathHandlerFollowsItsPublisher() {
        var vm = newVm();
        vm.load(Source.of("p.script", "export global fn heard(dt: f32) { print(\"p\"); }"));
        vm.load(Source.of("x.script", X + "export fn hear() { hold(heard); }"));
        vm.call("x", "hear");
        vm.permitReplacement("heard", "q");
        vm.load(Source.of("q.script", "export global fn heard(dt: f32) { print(1 / 0); }"));
        VmInvariants.check(vm);
        vm.call("x", "hear");

        vm.raise("tick", 1f);
        assertThat(reported).containsExactly("integer division by zero", "integer division by zero");
        assertThat(vm.faultCount("q")).isEqualTo(2);
        assertThat(vm.faultCount("x")).isZero();

        vm.reload(List.of(Source.of("q.script", "export global fn heard(dt: f32) { print(\"q\"); }")));
        VmInvariants.check(vm);
        assertThatThrownBy(() -> vm.reload(List.of(Source.of(
                        "q.script", "export global fn heard(dt: f32) { print(\"never\"); }\nvar bad = [1][3];"))))
                .isInstanceOf(ScriptTrap.class);
        VmInvariants.check(vm);
        printed.clear();
        vm.raise("tick", 1f);
        assertThat(printed).containsExactly("q", "q");
        VmInvariants.check(vm);
    }

    private Vm newVm() {
        var vm = engine.newVm(printed::add);
        vm.setEventTrapListener((_, trap) -> reported.add(trap.getMessage()));
        if (metering == Metering.METERED) {
            vm.setLimits(ResourceLimits.NONE);
        }
        return vm;
    }
}
