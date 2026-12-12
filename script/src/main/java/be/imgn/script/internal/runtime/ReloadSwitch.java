package be.imgn.script.internal.runtime;

import be.imgn.script.internal.runtime.VmRuntime.RestoredModule;
import be.imgn.script.internal.runtime.support.FunctionSlot;
import be.imgn.script.internal.runtime.support.FunctionValue;
import be.imgn.script.internal.runtime.support.Subscription;
import be.imgn.script.internal.save.SavedFunction;
import be.imgn.script.internal.vm.Dependency;
import be.imgn.script.internal.vm.GlobalEntry;
import be.imgn.script.internal.vm.Signature;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MutableCallSite;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/// The only way the switch of a reload changes the VM (milestone 7 design 11.5 phase 2), and the changes of
/// phase 3 other than what initialisers do: the registration of dependants and declared handlers, the
/// definition of new paths and first replacements. Each method is one change to one holder, so that the journal
/// of a rollback can record every change in one place. Used on the VM's thread, for one reload.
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
    void rebind(FunctionSlot slot, FunctionIdentity identity, SlotTarget target) {
        target.rebind(slot, identity);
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

    /// Unregisters the module `moduleName`, whose version the reload replaces, as a dependant of
    /// `oldDependencies`, those of that version.
    void removeDependant(String moduleName, List<Dependency> oldDependencies) {
        runtime.globals().removeDependant(moduleName, oldDependencies);
    }

    /// Registers the module `moduleName` as a dependant of `dependencies`, all defined (phase 3, before its
    /// initialisers run).
    void addDependant(String moduleName, List<Dependency> dependencies) {
        runtime.registerDependant(moduleName, dependencies);
    }

    /// Retires the publication at `path`, which the reload changes or removes (11.2): its handles refuse use, it
    /// leaves the definitions, and its call site, if it is a function's, traps naming the module `moduleName`.
    void retirePublication(String path, String moduleName) {
        var entry = Objects.requireNonNull(runtime.globals().entry(path), "a retired publication");
        if (entry.record().signature() instanceof Signature.ScriptFunctionSignature) {
            var callSite = entry.callSite();
            retarget(callSite, FunctionSlot.unavailableTarget(callSite.type(), moduleName));
        }
        runtime.globals().retirePublication(path);
    }

    /// Retires `value`, the VM's old value of the path `path`, which the reload retires, keeping `chain`, its
    /// description, for later saves, and forgets it: Java may hold it, and a new one takes the path's place.
    void retirePathValue(String path, FunctionValue value, String moduleName, @Nullable List<SavedFunction> chain) {
        var slot = value.slot();
        if (slot.isLinked() && !slot.isRetired()) {
            retire(slot, moduleName, chain);
        }
        runtime.removePathValue(path);
    }

    /// Invalidates the redefinition switch point, so that every snippet handle relinks at its next call
    /// (R2-S7): the reload retired a publication.
    void invalidateSwitchPoint() {
        runtime.globals().invalidateRedefinitionSwitchPoint();
    }

    /// Gives the publication at `path`, which the reload keeps, the signature `signature` of its publisher's new
    /// version.
    void refreshPublication(String path, Signature signature) {
        runtime.globals().refreshPublication(path, signature);
    }

    /// Retargets the call site of the function at `path`, which the reload keeps and a module of the batch owns,
    /// to `target`, that module's new function.
    void retargetPublication(String path, MethodHandle target) {
        var entry = Objects.requireNonNull(runtime.globals().entry(path), "a kept publication");
        retarget(entry.callSite(), target);
    }

    /// Defines `entry`, the new entry of a path a module of the batch publishes, once its initialisers ran
    /// (phase 3).
    void definePublication(GlobalEntry entry) {
        runtime.globals().definePublication(entry);
    }

    /// Makes the module `moduleName` of the batch the owner of the function at `path`, which it replaces for
    /// the first time with the host's permission, its call site calling `target` (phase 3).
    void replaceFunction(String path, String moduleName, MethodHandle target) {
        runtime.globals().replaceFunction(path, moduleName, target);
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
