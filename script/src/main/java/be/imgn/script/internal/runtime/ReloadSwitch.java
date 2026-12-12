package be.imgn.script.internal.runtime;

import be.imgn.script.internal.runtime.VmRuntime.RestoredModule;
import be.imgn.script.internal.runtime.support.FunctionSlot;
import be.imgn.script.internal.runtime.support.FunctionValue;
import be.imgn.script.internal.runtime.support.Subscription;
import be.imgn.script.internal.save.SavedFunction;
import be.imgn.script.internal.vm.Dependency;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MutableCallSite;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/// The only way the switch of a reload changes the VM (milestone 7 design 11.5 phase 2), and the registration of
/// declared handlers in phase 3: each method is one change to one holder, so that the journal of a rollback can
/// record every change in one place. Used on the VM's thread, for one reload.
final class ReloadSwitch {

    private final VmRuntime runtime;

    ReloadSwitch(VmRuntime runtime) {
        this.runtime = runtime;
    }

    /// Retargets `callSite`, a script or host call site the reload keeps or retires, to `target`.
    void retarget(MutableCallSite callSite, MethodHandle target) {
        callSite.setTarget(target);
    }

    /// Makes `slot`, a slot the reload keeps, the slot of `identity`, whose calls invoke `target` (S8).
    void rebind(FunctionSlot slot, FunctionIdentity identity, MethodHandle target) {
        slot.rebind(identity, target);
    }

    /// Retires `slot`, of the module `moduleName`, keeping `chain`, the description of its function, for later
    /// saves.
    void retire(FunctionSlot slot, String moduleName, @Nullable List<SavedFunction> chain) {
        slot.retire(moduleName);
        if (chain != null) {
            runtime.keepRetired(slot, chain);
        }
    }

    /// Puts `module`, a new version or an addition, in the VM's table.
    void putModule(InstalledModule module) {
        runtime.putModule(module);
    }

    /// Registers the module `moduleName` as a dependant of `dependencies`, in place of `oldDependencies`.
    void replaceDependant(String moduleName, List<Dependency> oldDependencies, List<Dependency> dependencies) {
        runtime.replaceDependant(moduleName, oldDependencies, dependencies);
    }

    /// Makes `last` the number of the last installation.
    void setLastInstallation(long last) {
        runtime.setLastInstallation(last);
    }

    /// Makes `values` the VM's values of their paths.
    void addPathValues(Map<String, FunctionValue> values) {
        runtime.addPathValues(values);
    }

    /// Links the slots the round trip made, `slots`, once the modules `defined` are in the VM's table.
    void link(RestoreSlots slots, List<RestoredModule> defined) {
        RestoredLinks.link(runtime, slots, defined);
    }

    /// Writes `scalars`, a round trip's value, into `cells`, a root's cells.
    void write(List<?> cells, @Nullable Object[] scalars) {
        RestoredCells.write(cells, scalars);
    }

    /// Sets the handler of `subscription`, which the round trip kept by identity, to `handler` (R2-S2); cancels
    /// it if `handler` is `null`.
    void setHandler(Subscription subscription, @Nullable FunctionValue handler) {
        if (handler == null) {
            subscription.cancelUncounted();
        } else {
            subscription.replaceHandler(handler);
        }
    }

    /// Removes the declared handlers of the installation `installation`, whose module the reload replaces, from
    /// every registry.
    void removeDeclaredHandlers(long installation) {
        for (var registry : runtime.events().registries()) {
            registry.removeDeclaredHandlers(installation);
        }
    }

    /// Registers the declared handlers of `module`, at its position (phase 3).
    void registerHandlers(RestoredModule module) {
        runtime.registerRestoredHandlers(module);
    }
}
