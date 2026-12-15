package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import be.imgn.script.internal.runtime.VmInvariants;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/// The cap on the subscriptions one module owns, in a metered VM (milestone 8 design AL7, plan refinement 18): each
/// module's count changes only where a subscribed entry becomes active or stops being active, and is checked by
/// `subscribe`, by `setLimits` and by a restore's first phase.
class SubscriptionCapTest {

    /// A module whose `add` subscribes a handler and keeps the handle, `cancelFirst` cancels the first one kept,
    /// and whose declared handler counts toward nothing.
    private static final String SUBSCRIBER = """
            var subs: List<Subscription> = [];
            on tick(dt) {}
            export fn add() { subs.add(events.tick.subscribe(fn(dt: f32) {})); }
            export fn addMany(n: i32) {
                var i = 0;
                while i < n {
                    add();
                    i += 1;
                }
            }
            export fn cancelFirst() { subs[0].cancel(); }
            """;

    private final Engine engine =
            Metering.METERED.builder().declareEvent("tick", ScriptType.F32).build();
    private final List<String> printed = new ArrayList<>();

    @Test
    void aSubscribePastTheCapTrapsUntilACancelFreesOne() {
        var vm = newVm(3);
        vm.load(Source.of("m.script", SUBSCRIBER));
        vm.call("m", "addMany", 3);

        var trap = catchThrowableOfType(ScriptTrap.class, () -> vm.call("m", "add"));

        assertThat(trap.kind()).isEqualTo(TrapKind.TOO_MANY_SUBSCRIPTIONS);
        assertThat(trap.getMessage()).isEqualTo("too many subscriptions (limit 3)");
        vm.call("m", "cancelFirst");
        vm.call("m", "add");
        assertTooMany(() -> vm.call("m", "add"));
        VmInvariants.check(vm);
    }

    /// A reload of a module at the cap keeps its count, so that its new initialiser's `subscribe` traps (P1-S10).
    @Test
    void aReloadOfAModuleAtTheCapKeepsItsCount() {
        var vm = newVm(3);
        vm.load(Source.of("m.script", SUBSCRIBER));
        vm.call("m", "addMany", 3);

        assertTooMany(() -> vm.reload(
                List.of(Source.of("m.script", SUBSCRIBER + "var extra = events.tick.subscribe(fn(dt: f32) {});\n"))));
        VmInvariants.check(vm);
    }

    /// `setLimits` refuses a cap below a module's count; lowered during a call, the cap applies to the call's next
    /// `subscribe`; inside a transaction's action, `setLimits` is refused (P2-S2).
    @Test
    void setLimitsChecksTheCountsAndAppliesToTheNextSubscribe() {
        var vm = newVm(3);
        vm.load(Source.of("m.script", SUBSCRIBER));
        vm.call("m", "addMany", 3);

        assertThatThrownBy(() -> vm.setLimits(limits(2)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("module 'm' owns 3 subscriptions, more than maxSubscriptions 2");
        assertTooMany(() -> vm.call("m", "add"));
        assertThatThrownBy(() -> vm.transaction(() -> vm.setLimits(limits(10))))
                .isInstanceOf(IllegalStateException.class);

        var other = newVm(10);
        other.defineFunction("lower", Runnable.class, () -> other.setLimits(limits(1)));
        other.load(Source.of("m.script", SUBSCRIBER + "export fn lowerThenAdd() { add(); lower(); add(); }"));
        assertTooMany(() -> other.call("m", "lowerThenAdd"));
        VmInvariants.check(other);
    }

    /// An action that subscribes up to the cap and is rolled back leaves the count as it found it (P1-S1).
    @Test
    void aRolledBackActionGivesItsSubscriptionsBack() {
        var vm = newVm(2);
        vm.load(Source.of("m.script", SUBSCRIBER));

        assertThatThrownBy(() -> vm.transaction(() -> {
                    vm.call("m", "addMany", 2);
                    vm.call("m", "add");
                }))
                .isInstanceOf(ScriptTrap.class);

        VmInvariants.check(vm);
        vm.call("m", "addMany", 2);
        VmInvariants.check(vm);
    }

    /// A save at exactly the cap, restored with a migration that adds a variable whose initialiser subscribes: the
    /// restore counts the loaded subscriptions, so the initialiser traps (P2-S1).
    @Test
    void aRestoreCountsTheLoadedSubscriptions() {
        var saved = newVm(2);
        saved.load(Source.of("m.script", SUBSCRIBER));
        saved.call("m", "addMany", 2);
        var bytes = saved.save();
        var vm = newVm(2);
        var modules = engine.compileAll(
                List.of(Source.of("m.script", SUBSCRIBER + "var extra = events.tick.subscribe(fn(dt: f32) {});\n")),
                vm.definitions());

        assertTooMany(() -> vm.restore(SavedVm.parse(bytes), modules));
    }

    /// A save in which one module owns more subscriptions than the cap is refused by the restore's first phase, the
    /// VM unchanged and usable: under a cap that admits it, the same VM restores it, and a host raise reports at
    /// most 8 of the module's traps (P1-B1, P2-S3, P2-S4).
    @Test
    void aRestoreRefusesAModuleOverTheCap() {
        var saved = newVm(Integer.MAX_VALUE);
        var trapping =
                Source.of("m.script", SUBSCRIBER.replace("fn(dt: f32) {}", "fn(dt: f32) { print(\"${1 / 0}\"); }"));
        saved.load(trapping);
        saved.call("m", "addMany", 3000);
        var bytes = saved.save();
        var vm = newVm(2000);
        var modules = engine.compileAll(List.of(trapping), vm.definitions());

        assertThatThrownBy(() -> vm.restore(SavedVm.parse(bytes), modules))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("the save's module 'm' owns 3000 subscriptions, more than maxSubscriptions 2000");
        VmInvariants.check(vm);

        vm.setLimits(limits(3000));
        vm.restore(SavedVm.parse(bytes), engine.compileAll(List.of(trapping), vm.definitions()));
        var admitted = vm;
        var reported = new ArrayList<ScriptTrap>();
        admitted.setEventTrapListener((_, trap) -> reported.add(trap));
        admitted.raise("tick", 1f);
        assertThat(reported).hasSize(8);
        VmInvariants.check(admitted);
    }

    /// A library that subscribes the functions it is given, owning them, and a reload of a module whose initialiser
    /// gives it functions up to the cap, then traps: the rollback gives the library its count back (P3-B1).
    @Test
    void aRolledBackReloadGivesALibraryItsCountBack() {
        var vm = newVm(1000);
        vm.load(Source.of("y.script", """
                var subs: List<Subscription> = [];
                export fn onTick(f: fn(f32)) { subs.add(events.tick.subscribe(f)); }
                export fn own(n: i32) {
                    var i = 0;
                    while i < n {
                        onTick(fn(dt: f32) {});
                        i += 1;
                    }
                }
                """));
        vm.call("y", "own", 100);

        assertThatThrownBy(() -> vm.reload(List.of(Source.of("x.script", """
                        import y;
                        fn fill() -> i32 {
                            var i = 0;
                            while i < 900 {
                                y.onTick(fn(dt: f32) {});
                                i += 1;
                            }
                            return 1 / (i - i);
                        }
                        var filled = fill();
                        """)))).isInstanceOf(ScriptTrap.class);

        VmInvariants.check(vm);
        vm.call("y", "own", 900);
        assertTooMany(() -> vm.call("y", "own", 1));
        VmInvariants.check(vm);
    }

    /// A failed installation whose initialiser subscribed through a library and whose declared handlers were
    /// registered: the library's count is given back, and the declared handlers took none (P3-M1).
    @Test
    void aFailedInstallationGivesALibraryItsCountBack() {
        var vm = newVm(10);
        vm.load(Source.of("y.script", """
                var subs: List<Subscription> = [];
                export fn onTick(f: fn(f32)) { subs.add(events.tick.subscribe(f)); }
                """));

        assertThatThrownBy(() -> vm.load(Source.of("x.script", """
                        import y;
                        on tick(dt) {}
                        on tick(dt) {}
                        fn fill() -> i32 {
                            var i = 0;
                            while i < 10 {
                                y.onTick(fn(dt: f32) {});
                                i += 1;
                            }
                            return 1 / (i - i);
                        }
                        var filled = fill();
                        """))).isInstanceOf(ScriptTrap.class);

        VmInvariants.check(vm);
        vm.load(Source.of("z.script", """
                import y;
                fn fill() -> i32 {
                    var i = 0;
                    while i < 10 {
                        y.onTick(fn(dt: f32) {});
                        i += 1;
                    }
                    return i;
                }
                var filled = fill();
                """));
        VmInvariants.check(vm);
    }

    private static void assertTooMany(Runnable call) {
        var trap = catchThrowableOfType(ScriptTrap.class, call::run);
        assertThat(trap).as("the subscribe past the cap").isNotNull();
        assertThat(trap.kind()).isEqualTo(TrapKind.TOO_MANY_SUBSCRIPTIONS);
    }

    private static ResourceLimits limits(int maxSubscriptions) {
        return ResourceLimits.NONE.withMaxSubscriptions(maxSubscriptions);
    }

    private Vm newVm(int maxSubscriptions) {
        var vm = engine.newVm(printed::add);
        vm.setLimits(limits(maxSubscriptions));
        return vm;
    }
}
