package be.imgn.script.internal.runtime;

import be.imgn.script.internal.runtime.support.EventRegistry;
import be.imgn.script.internal.runtime.support.FunctionSlot;
import be.imgn.script.internal.runtime.support.FunctionValue;
import be.imgn.script.internal.runtime.support.RuntimeHooks;
import be.imgn.script.internal.runtime.support.Subscription;
import be.imgn.script.internal.save.SavedFunction;
import be.imgn.script.internal.vm.Cells;
import be.imgn.script.internal.vm.GlobalEntry;
import be.imgn.script.internal.vm.GlobalState;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MutableCallSite;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/// The journal of a reload (milestone 7 design 11.5): what the VM was before phases 2 and 3 changed it, so that a
/// failure in them leaves the VM as it was.
///
/// It records two kinds of holders. **The VM-wide holders**, once, when the switch begins: those the new code
/// of phase 3 may change as well as the switch (the event registries' arrays and subscription counters, the
/// generator, the writable host variables, the VM's values of global paths, which snippets made in phase 3
/// add to), and the global definitions, which copy-on-write makes cheap to record whole (the definition table,
/// the entries, and each entry's record, bridge, retirement and dependants). **The holders the switch alone
/// changes**, an entry per change, which [ReloadSwitch] records before it makes it: call-site targets, slots,
/// retired descriptions, cells, subscription handlers, module records and the installation counter.
///
/// [#rollBack(Created)] replays the entries backwards, then puts the VM-wide holders back, which withdraws the
/// subscriptions made since (never one that existed before), makes what the reload created trap, invalidates
/// the redefinition switch point so that snippet handles made meanwhile relink to the old definitions, and
/// recounts. Used on the VM's thread, for one reload.
final class ReloadJournal {

    private final VmRuntime runtime;
    private final GlobalState.Mark definitions;
    private final Map<String, FunctionValue> pathValues;
    private final List<RegistryState> registries;
    private final long generatorState;
    private final List<CellValue> hostVariables;
    private final List<Entry> entries = new ArrayList<>();

    /// Records the VM-wide holders of `runtime`, whose switch is about to begin.
    ReloadJournal(VmRuntime runtime) {
        this.runtime = runtime;
        this.definitions = runtime.globals().mark();
        this.pathValues = runtime.pathValuesCopy();
        this.registries = new ArrayList<>();
        for (var registry : runtime.events().registries()) {
            registries.add(new RegistryState(registry));
        }
        this.generatorState = runtime.random().state();
        this.hostVariables = new ArrayList<>();
        for (var entry : runtime.globals().writableHostVariables()) {
            for (var cell : cellsOf(entry)) {
                hostVariables.add(new CellValue(cell, Cells.get(cell)));
            }
        }
    }

    private static List<Object> cellsOf(GlobalEntry entry) {
        return entry.scalarCells().isEmpty() ? List.of(entry.cell()) : entry.scalarCells();
    }

    // Entries, recorded before each change.

    /// Records the target of `callSite`, which is about to change.
    void callSite(MutableCallSite callSite) {
        entries.add(new CallSiteTarget(callSite, callSite.getTarget()));
    }

    /// Records the identity, target and retirement of `slot`, which is about to be rebound or retired.
    void slot(FunctionSlot slot) {
        entries.add(new SlotState(slot, slot.identity(), slot.target(), slot.callee(), slot.isRetired()));
    }

    /// Records the description kept of the retired slot `slot`, if any, which is about to be replaced.
    void retiredDescription(FunctionSlot slot) {
        entries.add(new RetiredDescription(slot, runtime.retiredFunction(slot)));
    }

    /// Records the value of `cell`, which is about to be written.
    void cell(Object cell) {
        entries.add(new CellValue(cell, Cells.get(cell)));
    }

    /// Records the handler of `subscription`, which is about to be replaced, or cancelled if `cancelling`.
    void handler(Subscription subscription, boolean cancelling) {
        var handler = subscription.value();
        if (handler != null) {
            entries.add(new SubscriptionHandler(subscription, handler, cancelling));
        }
    }

    /// Records the VM's record of the module `moduleName`, `null` if it has none, which is about to be replaced.
    void module(String moduleName) {
        entries.add(new ModuleRecord(moduleName, runtime.module(moduleName)));
    }

    /// Records the number of the VM's last installation, which is about to change.
    void lastInstallation() {
        entries.add(new LastInstallation(runtime.lastInstallation()));
    }

    // The rollback.

    /// Puts the VM back as this journal recorded it, then makes what the reload created, `created`, trap, so
    /// that nothing the host or a snippet took from it during the reload runs the new code (milestone 7 design
    /// 11.5).
    void rollBack(Created created) {
        RuntimeHooks.reach(RuntimeHooks.RELOAD_ROLLBACK);
        for (var index = entries.size() - 1; index >= 0; index--) {
            entries.get(index).undo(runtime);
        }
        runtime.globals().reinstate(definitions);
        runtime.reinstatePathValues(pathValues);
        reinstateRegistries();
        runtime.random().restoreState(generatorState);
        hostVariables.forEach(variable -> variable.undo(runtime));
        retire(created);
        runtime.globals().invalidateRedefinitionSwitchPoint();
        // Releases the new state. The old state's counts are exact already: the round trip rebuilt every mortal
        // object the roots reach, and the new code reaches no other mortal object (what Java holds is frozen,
        // immortal), so neither the switch's recount nor phase 3 changed them. The recount keeps that true
        // whatever a later change lets the new code reach.
        runtime.entryState().recount();
    }

    /// Puts each registry's array and counter back, without the subscriptions that existed before and were
    /// cancelled meanwhile (design 11.5's documented exceptions): this withdraws the subscriptions made since
    /// the journal began, which only the new code's holders, dropped with it, can reach.
    private void reinstateRegistries() {
        for (var state : registries) {
            state.registry.reinstate(state.entries, state.subscriptions);
        }
    }

    /// Makes what the reload created trap with `function unavailable`: the slots of the new code, and the script
    /// and host call sites of the new units. The call sites of the entries it made need not trap: only the
    /// links of snippets, which the switch point guards, reach them.
    private static void retire(Created created) {
        for (var slot : created.slots()) {
            if (slot.isLinked() && !slot.isRetired()) {
                slot.retire(slot.identity().module());
            }
        }
        created.callSites().forEach(ReloadJournal::trap);
    }

    private static void trap(MutableCallSite callSite, String moduleName) {
        callSite.setTarget(FunctionSlot.unavailableTarget(callSite.type(), moduleName));
    }

    /// What a reload created that the host or a snippet may have taken during its phases 2 and 3, which its
    /// rollback makes trap.
    ///
    /// @param slots the slots of the new units, of the values of global paths and of the unavailable values
    ///     its round trip made
    /// @param callSites the script and host call sites of the new units, which they did not take over from the
    ///     versions they replace, each with the module its trap names
    record Created(List<FunctionSlot> slots, Map<MutableCallSite, String> callSites) {}

    /// A registry as the journal recorded it.
    private static final class RegistryState {

        private final EventRegistry registry;

        /// The registry's array, never changed: the registry replaces it.
        private final Subscription[] entries;

        private final long subscriptions;

        RegistryState(EventRegistry registry) {
            this.registry = registry;
            this.entries = registry.snapshot();
            this.subscriptions = registry.subscriptionCount();
        }
    }

    /// A change the switch made, which the rollback undoes.
    private sealed interface Entry {

        /// Undoes the change in `runtime`.
        void undo(VmRuntime runtime);
    }

    private record CallSiteTarget(MutableCallSite callSite, MethodHandle target) implements Entry {

        @Override
        public void undo(VmRuntime runtime) {
            callSite.setTarget(target);
        }
    }

    private record SlotState(
            FunctionSlot slot,
            FunctionIdentity identity,
            MethodHandle target,
            @Nullable Object callee,
            boolean retired) implements Entry {

        @Override
        public void undo(VmRuntime runtime) {
            slot.reinstate(identity, target, callee, retired);
        }
    }

    private record RetiredDescription(
            FunctionSlot slot, @Nullable List<SavedFunction> chain) implements Entry {

        @Override
        public void undo(VmRuntime runtime) {
            runtime.reinstateRetired(slot, chain);
        }
    }

    private record CellValue(Object cell, @Nullable Object value) implements Entry {

        @Override
        public void undo(VmRuntime runtime) {
            Cells.set(cell, value);
        }
    }

    /// The handler a subscription had; `cancelling` if the switch cancelled it. A subscription cancelled since
    /// by other code, through a handle, stays cancelled (design 11.5's documented exceptions).
    private record SubscriptionHandler(Subscription subscription, FunctionValue handler, boolean cancelling)
            implements Entry {

        @Override
        public void undo(VmRuntime runtime) {
            if (cancelling || !subscription.isCancelled()) {
                subscription.reinstateHandler(handler);
            }
        }
    }

    private record ModuleRecord(String moduleName, @Nullable InstalledModule module) implements Entry {

        @Override
        public void undo(VmRuntime runtime) {
            if (module == null) {
                runtime.removeModule(moduleName);
            } else {
                runtime.putModule(module);
            }
        }
    }

    private record LastInstallation(long last) implements Entry {

        @Override
        public void undo(VmRuntime runtime) {
            runtime.setLastInstallation(last);
        }
    }
}
