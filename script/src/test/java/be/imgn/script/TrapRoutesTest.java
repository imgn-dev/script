package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.runtime.VmInvariants;
import be.imgn.script.internal.runtime.support.Meter;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.EnumSource;

/// Every route by which a trap reaches a dispatcher (milestone 8 design ED4's table), in both modes: a trap is
/// charged 8,192 steps (metered) and counted toward its module's allowance of 8 per dispatch once per VM, where a
/// dispatch of the VM first reports it, and counted as a fault once, where it first leaves script control.
///
/// Each case gives the module `m` nine handlers of `tick` that each reach the dispatcher by the route, and raises
/// `tick` from a script, on the call's share: how many of the nine are reported tells how often the route took the
/// allowance (eight if once each, nine if never), and the steps the call spent, in units of 8,192, how often it was
/// charged.
@ParameterizedClass
@EnumSource(Metering.class)
class TrapRoutesTest {

    private static final int HANDLERS = 9;

    private final Metering metering;
    private final Engine engine;
    private final List<String> printed = new ArrayList<>();

    TrapRoutesTest(Metering metering) {
        this.metering = metering;
        engine = metering.builder()
                .declareEvent("tick", ScriptType.F32)
                .declareEvent("ping", ScriptType.F32)
                .declareClass(TransactionFixtures.Action.class)
                .declareClass(TransactionFixtures.Stash.class)
                .build();
    }

    /// A handler's own trap: charged, toward the allowance and counted, each once.
    @Test
    void aHandlersOwnTrap() {
        var vm = newVm();
        var reported = listen(vm);

        var spent = raiseThrough(vm, "print(1 / 0);");

        assertThat(reported).hasSize(8);
        assertCharged(spent, 8);
        assertThat(vm.faultCount("m")).isEqualTo(8);
        VmInvariants.check(vm);
    }

    /// A trap through a Java callback the handler gave Java, which lets it through: counted where the callback's
    /// entry abandoned, charged and toward the allowance in the dispatch.
    @Test
    void throughAJavaCallback() {
        var vm = newVm();
        var stash = new TransactionFixtures.Stash();
        vm.defineReadOnlyVariable("stash", ScriptType.of(TransactionFixtures.Stash.class), stash);
        var reported = listen(vm);

        var spent = raiseThrough(vm, "stash.keep(fn() { print(1 / 0); }); stash.run(stash.size() - 1);");

        assertThat(reported).hasSize(8);
        assertCharged(spent, 8);
        assertThat(vm.faultCount("m")).isEqualTo(8);
        VmInvariants.check(vm);
    }

    /// A trap through a host function that called back into the VM: counted at the nested entry, charged and
    /// toward the allowance in the dispatch.
    @Test
    void throughAHostFunctionCallingBack() {
        var vm = newVm();
        vm.defineFunction("again", Runnable.class, () -> vm.call("m", "boom"));
        var reported = listen(vm);

        var spent = raiseThrough(vm, "again();");

        assertThat(reported).hasSize(8);
        assertCharged(spent, 8);
        assertThat(vm.faultCount("m")).isEqualTo(8);
        VmInvariants.check(vm);
    }

    /// A nested script raise without a listener, whose first trap leaves through the raising handler: charged and
    /// toward an allowance in the inner dispatch only, so the outer one reports all nine.
    @Test
    void throughANestedScriptRaise() {
        var vm = newVm();

        var trap = catchThrowableOfType(ScriptTrap.class, () -> raiseThrough(vm, "events.ping.raise(1.0);"));

        assertThat(trap.getSuppressed()).hasSize(HANDLERS - 1);
        assertCharged(spentBy(vm), HANDLERS);
        assertThat(vm.faultCount("m")).isEqualTo(HANDLERS);
        VmInvariants.check(vm);
    }

    /// A nested host raise, by host code in a handler, whose first trap host code lets through: as a nested
    /// script raise.
    @Test
    void throughANestedHostRaise() {
        var vm = newVm();
        vm.defineFunction("hostRaise", Runnable.class, () -> vm.raise("ping", 1f));

        var trap = catchThrowableOfType(ScriptTrap.class, () -> raiseThrough(vm, "hostRaise();"));

        assertThat(trap.getSuppressed()).hasSize(HANDLERS - 1);
        assertCharged(spentBy(vm), HANDLERS);
        assertThat(vm.faultCount("m")).isEqualTo(HANDLERS);
        VmInvariants.check(vm);
    }

    /// A trap the listener lets out of the inner dispatch: reported there, so the outer dispatch reports it again,
    /// neither charging it nor taking the allowance.
    @Test
    void aTrapTheListenerLetsOut() {
        var vm = newVm();
        var reported = new ArrayList<String>();
        vm.setEventTrapListener((path, trap) -> {
            reported.add(path);
            if (path.equals("ping")) {
                throw trap;
            }
        });

        var spent = raiseThrough(vm, "events.ping.raise(1.0);");

        assertThat(reported.stream().filter("tick"::equals)).hasSize(HANDLERS);
        assertThat(reported.stream().filter("ping"::equals)).hasSize(HANDLERS);
        assertCharged(spent, HANDLERS);
        assertThat(vm.faultCount("m")).isEqualTo(HANDLERS);
        VmInvariants.check(vm);
    }

    /// `module disabled`, a handler calling a disabled module: charged and toward the allowance, never counted.
    @Test
    void aModuleDisabledTrap() {
        var vm = newVm();
        vm.load(Source.of("lib.script", "export global fn answer() -> i32 { return 42; }"));
        vm.disableModule("lib");
        var reported = listen(vm);

        var spent = raiseThrough(vm, "print(answer());");

        assertThat(reported).hasSize(8);
        assertCharged(spent, 8);
        assertThat(vm.faultCount("m")).isZero();
        assertThat(vm.faultCount("lib")).isZero();
        VmInvariants.check(vm);
    }

    /// A trap of another VM that host code rethrows into a handler, naming a module this VM does not have: charged
    /// and toward the allowance here, since no dispatch of this VM reported it, and counted by neither VM again.
    @Test
    void aTrapOfAnotherVm() {
        var other = newVm();
        other.load(Source.of("x.script", "export fn boom() -> i32 { return 1 / 0; }"));
        var vm = newVm();
        vm.defineFunction("foreign", Runnable.class, () -> other.call("x", "boom"));
        var reported = listen(vm);

        var spent = raiseThrough(vm, "foreign();");

        assertThat(reported).hasSize(8);
        assertCharged(spent, 8);
        assertThat(vm.faultCount("m")).isZero();
        assertThat(other.faultCount("x")).isEqualTo(8);
        VmInvariants.check(vm);
    }

    /// Loads into `vm` the module `m`, nine handlers of `tick` each running `route`, and a handler of `ping` that
    /// traps; calls its `go`, which raises `tick`, and returns the steps the call spent.
    private long raiseThrough(Vm vm, String route) {
        vm.load(Source.of("m.script", """
                export fn boom() -> i32 { return 1 / 0; }
                on ping(x) { print(1 / 0); }
                export fn go() { events.tick.raise(1.0); }
                """ + ("on tick(dt) { " + route + " }\n").repeat(HANDLERS)));
        vm.call("m", "go");
        return spentBy(vm);
    }

    /// Returns the steps the last call into `vm` spent, 0 in an unmetered VM.
    private static long spentBy(Vm vm) {
        var meter = ApiAccess.factory().runtimeOf(vm).meter();
        return meter == null ? 0 : ResourceLimits.UNLIMITED - meter.stepsLeft();
    }

    /// Checks that `spent` steps hold `charges` handler-trap charges, the handlers' own work being far less than
    /// one, in a metered VM.
    private void assertCharged(long spent, int charges) {
        if (metering == Metering.METERED) {
            assertThat(spent / Meter.TRAP_STEPS).isEqualTo(charges);
        }
    }

    private static List<String> listen(Vm vm) {
        var reported = new ArrayList<String>();
        vm.setEventTrapListener((_, trap) -> reported.add(Objects.requireNonNull(trap.getMessage())));
        return reported;
    }

    private Vm newVm() {
        var vm = engine.newVm(printed::add);
        if (metering == Metering.METERED) {
            vm.setLimits(ResourceLimits.NONE);
        }
        return vm;
    }
}
