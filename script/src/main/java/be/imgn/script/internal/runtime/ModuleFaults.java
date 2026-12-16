package be.imgn.script.internal.runtime;

import be.imgn.script.ScriptTrap;
import be.imgn.script.TrapKind;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.runtime.support.DispatchStack;
import be.imgn.script.internal.runtime.support.FunctionSlot;
import be.imgn.script.internal.runtime.support.ModuleIndex;
import be.imgn.script.internal.vm.GlobalEntry;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MutableCallSite;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.function.ToIntFunction;

/// The fault isolation of one VM (milestone 8 design 11): the indices of its modules, the fault count of each, and
/// the targets each disabled module's slots and call sites had before [#disable] replaced them.
///
/// **Module indices** (design ED1, plan refinement 17) are dense, one per installation of a module, and never given
/// twice: a fresh one at each installation, at a reload's addition, and for each module a restore builds; a reload
/// keeps the indices of the modules it replaces. [ModuleIndex#NONE] is no module's. The index table is bookkeeping,
/// not state: an index whose installation failed, or that a refused restore took, is simply never used again.
///
/// **Counts** (FI1, FI2) are kept by index, so a reload keeps them and a module removed and added again starts at
/// 0. A trap is counted once, where it first leaves script control: a budget or VM-size trap that left a handler
/// against the handler's module, which spent the share; any other trap with a budget owner against the owner, which
/// may be a caller of the module whose code ran; and every other trap against the module it names.
///
/// **Disabling** (FI3) retargets every way into the module's code to a `module disabled` trap: its function slots,
/// its script call sites, its host call sites and the call sites of the paths it publishes; the dispatcher reads
/// the module's flag in the [DispatchStack] per handler (ED3). Enabling puts each target back, unless something
/// else retargeted it meanwhile.
///
/// Used on the VM's thread only.
final class ModuleFaults {

    /// The counts a new table has room for before it grows.
    private static final int INITIAL_MODULES = 8;

    private final DispatchStack dispatches;

    /// The index of the installed module of a name, [ModuleIndex#NONE] if none is.
    private final ToIntFunction<String> indexOfInstalled;

    /// The last index given.
    private int lastIndex = ModuleIndex.NONE;

    /// The fault count of each module, by index.
    private long[] counts = new long[INITIAL_MODULES];

    /// The targets each disabled module's retargeting replaced, by module index; looked up only.
    private final Map<Integer, List<Retargeted>> replaced = new HashMap<>();

    /// Creates the fault isolation of a VM whose dispatches keep their state in `dispatches`, and which finds the
    /// index of an installed module by name with `indexOfInstalled`.
    ModuleFaults(DispatchStack dispatches, ToIntFunction<String> indexOfInstalled) {
        this.dispatches = dispatches;
        this.indexOfInstalled = indexOfInstalled;
    }

    /// Returns a fresh index for a new installation of the module `name`, never given before, which shares granted
    /// to it name (design ED1).
    int newIndex(String name) {
        lastIndex++;
        dispatches.nameModule(lastIndex, name);
        return lastIndex;
    }

    /// Returns the last index given; for the checks of tests.
    int lastIndex() {
        return lastIndex;
    }

    /// Counts `trap`, which leaves script control, as a fault of the module of the handler it left first if it is a
    /// budget or VM-size trap, else of its [ScriptTrap#budgetOwner()] if it has one, else of the module it names
    /// (FI1), unless it was counted already, is `module disabled` (the host's decision) or names no installed
    /// module.
    void count(ScriptTrap trap) {
        count(trap, ModuleIndex.NONE);
    }

    /// Counts `trap`, which a handler of the module of index `subscriber` threw through a retired slot, as
    /// [#count(ScriptTrap)] does, except that a `function unavailable` trap counts against the subscriber, whose
    /// code the handler runs on (design ED1), rather than against the module the trap names, whose code never ran;
    /// `subscriber` is [ModuleIndex#NONE] for any other handler.
    void count(ScriptTrap trap, int subscriber) {
        if (!ApiAccess.factory().markCounted(trap) || trap.kind() == TrapKind.MODULE_DISABLED) {
            return;
        }
        var handlerModule = ApiAccess.factory().faultModule(trap);
        int index;
        if (handlerModule != ModuleIndex.NONE) {
            index = handlerModule;
        } else if (subscriber != ModuleIndex.NONE && trap.kind() == TrapKind.FUNCTION_UNAVAILABLE) {
            index = subscriber;
        } else {
            index = indexOfInstalled.applyAsInt(trap.budgetOwner().orElse(trap.moduleName()));
        }
        if (index == ModuleIndex.NONE) {
            return;
        }
        if (index >= counts.length) {
            counts = Arrays.copyOf(counts, Math.max(index + 1, counts.length * 2));
        }
        counts[index]++;
    }

    /// Returns the fault count of the module of index `index`.
    long faultCount(int index) {
        return index < counts.length ? counts[index] : 0;
    }

    /// Returns whether the module of index `index` is disabled.
    boolean isDisabled(int index) {
        return dispatches.isDisabled(index);
    }

    /// Returns the indices of the disabled modules, ascending; for the checks of tests.
    List<Integer> disabledIndices() {
        var indices = new ArrayList<Integer>();
        for (var index = 1; index <= lastIndex; index++) {
            if (dispatches.isDisabled(index)) {
                indices.add(index);
            }
        }
        return indices;
    }

    /// Disables `module`, whose published paths' entries are `entries` (design FI3): unless it is disabled
    /// already, retargets its slots, its script and host call sites and those entries' call sites to the `module
    /// disabled` trap, recording what each had, then sets its flag.
    void disable(InstalledModule module, List<GlobalEntry> entries) {
        var index = module.links().moduleIndex();
        if (dispatches.isDisabled(index)) {
            return;
        }
        var name = module.name();
        var retargeted = new ArrayList<Retargeted>();
        for (var slot : module.links().ownSlots()) {
            if (slot.isLinked() && !slot.isRetired()) {
                var trap = FunctionSlot.disabledTarget(slot.target().type(), name);
                retargeted.add(new DisabledSlot(slot, slot.replaceTarget(trap), trap));
            }
        }
        for (var callSite : module.links().sortedCallSites()) {
            retargeted.add(retarget(callSite, name));
        }
        for (var call : sortedHostCalls(module)) {
            retargeted.add(retarget(call.callSite(), name));
        }
        for (var entry : entries) {
            if (entry.isFunction()) {
                retargeted.add(retarget(entry.callSite(), name));
            }
        }
        replaced.put(index, retargeted);
        dispatches.setDisabled(index, true);
    }

    /// Retargets, if `module` is disabled, each slot and script call site of it made since it was disabled to the
    /// `module disabled` trap, recording what each had, so that enabling it puts them back: a unit linking
    /// the module, an importer installed or reloaded or a console snippet (milestone 9 design 5.2), makes call
    /// sites and function values in its links, and its calls into a disabled module trap as every other way into
    /// the module does.
    void disableNewTargets(InstalledModule module) {
        var retargeted = replaced.get(module.links().moduleIndex());
        if (retargeted == null) {
            return;
        }
        // Slots and call sites have identity equality.
        var known = new HashSet<Object>();
        retargeted.forEach(target -> known.add(target.subject()));
        var name = module.name();
        for (var slot : module.links().ownSlots()) {
            if (slot.isLinked() && !slot.isRetired() && !known.contains(slot)) {
                var trap = FunctionSlot.disabledTarget(slot.target().type(), name);
                retargeted.add(new DisabledSlot(slot, slot.replaceTarget(trap), trap));
            }
        }
        for (var callSite : module.links().sortedCallSites()) {
            if (!known.contains(callSite)) {
                retargeted.add(retarget(callSite, name));
            }
        }
    }

    /// Enables `module` (design FI3): unless it is enabled already, puts back every target its disabling replaced
    /// and that still traps, then clears its flag.
    void enable(InstalledModule module) {
        var index = module.links().moduleIndex();
        var retargeted = replaced.remove(index);
        if (retargeted != null) {
            retargeted.forEach(Retargeted::restore);
        }
        dispatches.setDisabled(index, false);
    }

    private static List<HostCalls.ExportedCall.Callable> sortedHostCalls(InstalledModule module) {
        var calls = new ArrayList<HostCalls.ExportedCall.Callable>();
        module.exportedFunctions().entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(entry -> {
                    if (entry.getValue() instanceof HostCalls.ExportedCall.Callable callable) {
                        calls.add(callable);
                    }
                });
        return calls;
    }

    private static Retargeted retarget(MutableCallSite callSite, String moduleName) {
        var former = callSite.getTarget();
        var trap = FunctionSlot.disabledTarget(callSite.type(), moduleName);
        callSite.setTarget(trap);
        return new DisabledCallSite(callSite, former, trap);
    }

    /// A target a disabling replaced.
    private sealed interface Retargeted {

        /// Puts the former target back, if the disabling's target is still there.
        void restore();

        /// Returns the slot or call site retargeted.
        Object subject();
    }

    private record DisabledSlot(FunctionSlot slot, MethodHandle former, MethodHandle trap) implements Retargeted {

        @Override
        public Object subject() {
            return slot;
        }

        @Override
        public void restore() {
            if (slot.isLinked() && trap.equals(slot.target())) {
                slot.replaceTarget(former);
            }
        }
    }

    private record DisabledCallSite(MutableCallSite callSite, MethodHandle former, MethodHandle trap)
            implements Retargeted {

        @Override
        public Object subject() {
            return callSite;
        }

        @Override
        public void restore() {
            if (trap.equals(callSite.getTarget())) {
                callSite.setTarget(former);
            }
        }
    }
}
