package be.imgn.script.docs.examples.limits;

import be.imgn.script.Engine;
import be.imgn.script.ResourceLimits;
import be.imgn.script.ScriptTrap;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.TrapKind;
import be.imgn.script.Vm;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/// A game that runs mods it does not trust: a metered engine with limits, stricter limits while a mod installs, and
/// a module disabled once it passes a limit or traps three times.
final class ModHost {

    private static final Set<TrapKind> LIMITS = Set.of(
            TrapKind.EXECUTION_BUDGET_EXCEEDED,
            TrapKind.ALLOCATION_BUDGET_EXCEEDED,
            TrapKind.VM_SIZE_EXCEEDED,
            TrapKind.CALL_DEPTH_EXCEEDED);

    private final List<String> log = new ArrayList<>();
    private final Vm vm;

    ModHost(Vm vm) {
        this.vm = vm;
        vm.setEventTrapListener((event, trap) -> judge(trap));
    }

    /// Returns the engine of the game: metered, with limits on every call.
    static Engine engine() {
        return Engine.builder()
                .metering(true)
                .limits(ResourceLimits.DEFAULT
                        .withExecutionBudget(200_000)
                        .withAllocationBudget(1 << 20)
                        .withMaxCollectionLength(10_000)
                        .withMaxStringLength(10_000)
                        .withMaxVmSize(4 << 20)
                        .withMaxCoroutines(16))
                .declareEvent("turn.ended", ScriptType.I32)
                .build();
    }

    /// Installs a mod under a tighter execution budget than the game's own calls.
    void install(Source mod) {
        var limits = vm.limits();
        vm.setLimits(limits.withExecutionBudget(50_000));
        try {
            vm.load(mod);
        } finally {
            vm.setLimits(limits);
        }
    }

    /// Ends a turn: every mod's handlers run, each on a budget of its own.
    void endTurn(int turn) {
        vm.raise("turn.ended", turn);
    }

    private void judge(ScriptTrap trap) {
        var module = trap.budgetOwner().orElse(trap.moduleName());
        log.add(module + ": " + trap.getMessage());
        if (LIMITS.contains(trap.kind()) || vm.faultCount(module) >= 3) {
            vm.disableModule(module);
            log.add(module + " disabled");
        }
    }

    List<String> log() {
        return log;
    }
}
