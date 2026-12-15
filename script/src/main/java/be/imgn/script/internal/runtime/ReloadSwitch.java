package be.imgn.script.internal.runtime;

import be.imgn.script.internal.runtime.VmRuntime.RestoredModule;
import be.imgn.script.internal.runtime.support.FunctionSlot;
import be.imgn.script.internal.runtime.support.FunctionValue;
import be.imgn.script.internal.runtime.support.RuntimeHooks;
import be.imgn.script.internal.runtime.support.Subscription;
import be.imgn.script.internal.save.SaveWork;
import be.imgn.script.internal.save.SavedFunction;
import be.imgn.script.internal.vm.Dependency;
import be.imgn.script.internal.vm.GlobalEntry;
import be.imgn.script.internal.vm.ModuleInterface;
import be.imgn.script.internal.vm.Signature;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MutableCallSite;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/// The only way a reload changes the VM after its first phase (milestone 7 design 11.5): the switch of phase 2;
/// the changes of phase 3 other than what initialisers do, the registration of dependants and declared
/// handlers, the definition of new paths and first replacements, and the new interfaces. Each method records
/// in the reload's [ReloadJournal] what it is about to change, unless the journal recorded that holder when the
/// switch began (the definitions, the registries, the VM's values of global paths), then changes it, then
/// reaches the test hook [RuntimeHooks#RELOAD_SWITCH], so that a test can fail the reload after any change.
/// Used on the VM's thread, for one reload.
final class ReloadSwitch {

    private final VmRuntime runtime;
    private final ReloadJournal journal;

    ReloadSwitch(VmRuntime runtime, ReloadJournal journal) {
        this.runtime = runtime;
        this.journal = journal;
    }

    /// Retargets `callSite`, a script or host call site the reload keeps or retires, to `target`.
    void retarget(MutableCallSite callSite, MethodHandle target) {
        journal.callSite(callSite);
        callSite.setTarget(target);
        changed();
    }

    /// Makes `slot`, a slot the reload keeps, the slot of `identity`, whose calls invoke `target` (S8).
    void rebind(FunctionSlot slot, FunctionIdentity identity, SlotTarget target) {
        journal.slot(slot);
        target.rebind(slot, identity);
        changed();
    }

    /// Retires `slot`, of the module `moduleName`, keeping `chain`, the description of its function, for later
    /// saves.
    void retire(FunctionSlot slot, String moduleName, @Nullable List<SavedFunction> chain) {
        journal.slot(slot);
        slot.retire(moduleName);
        if (chain != null) {
            journal.retiredDescription(slot);
            runtime.keepRetired(slot, chain);
        }
        changed();
    }

    /// Puts `module`, a new version or an addition, in the VM's table.
    void putModule(InstalledModule module) {
        journal.module(module.name());
        runtime.putModule(module);
        changed();
    }

    /// Makes the module `moduleName` of the batch count as installed, its initialisers run and its handlers
    /// registered (phase 3).
    void markInstalled(String moduleName) {
        journal.module(moduleName);
        runtime.markRestoredInstalled(moduleName);
        changed();
    }

    /// Unregisters the module `moduleName`, whose version the reload replaces, as a dependant of
    /// `oldDependencies`, those of that version.
    void removeDependant(String moduleName, List<Dependency> oldDependencies) {
        runtime.globals().removeDependant(moduleName, oldDependencies);
        changed();
    }

    /// Registers the module `moduleName` as a dependant of `dependencies`, all defined (phase 3, before its
    /// initialisers run).
    void addDependant(String moduleName, List<Dependency> dependencies) {
        runtime.registerDependant(moduleName, dependencies);
        changed();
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
        changed();
    }

    /// Retires `value`, the VM's old value of the path `path`, which the reload retires, keeping `chain`, its
    /// description, for later saves, and forgets it: Java may hold it, and a new one takes the path's place.
    void retirePathValue(String path, FunctionValue value, String moduleName, @Nullable List<SavedFunction> chain) {
        var slot = value.slot();
        if (slot.isLinked() && !slot.isRetired()) {
            retire(slot, moduleName, chain);
        }
        runtime.removePathValue(path);
        changed();
    }

    /// Invalidates the redefinition switch point, so that every snippet handle relinks at its next call
    /// (R2-S7): the reload retired a publication. A rollback invalidates it again, a switch point being valid
    /// only once.
    void invalidateSwitchPoint() {
        runtime.globals().invalidateRedefinitionSwitchPoint();
        changed();
    }

    /// Gives the publication at `path`, which the reload keeps, the signature `signature` of its publisher's new
    /// version.
    void refreshPublication(String path, Signature signature) {
        runtime.globals().refreshPublication(path, signature);
        changed();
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
        changed();
    }

    /// Makes the module `moduleName` of the batch the owner of the function at `path`, which it replaces for
    /// the first time with the host's permission, its call site calling `target` (phase 3).
    void replaceFunction(String path, String moduleName, MethodHandle target) {
        var entry = Objects.requireNonNull(runtime.globals().entry(path), "a replaced function");
        journal.callSite(entry.callSite());
        var index = Objects.requireNonNull(runtime.module(moduleName), "the replacing module")
                .links()
                .moduleIndex();
        runtime.globals().replaceFunction(path, moduleName, index, target);
        changed();
    }

    /// Makes `last` the number of the last installation.
    void setLastInstallation(long last) {
        journal.lastInstallation();
        runtime.setLastInstallation(last);
        changed();
    }

    /// Makes `values` the VM's values of their paths.
    void addPathValues(Map<String, FunctionValue> values) {
        runtime.addPathValues(values);
        changed();
    }

    /// Links the slots the round trip made, `slots`, once the modules `defined` are in the VM's table: all of
    /// them new, which a rollback retires.
    void link(RestoreSlots slots, List<RestoredModule> defined) {
        RestoredLinks.link(runtime, slots, defined);
        changed();
    }

    /// Writes `scalars`, a round trip's value, into `cells`, a root's cells.
    void write(List<?> cells, @Nullable Object[] scalars) {
        cells.forEach(journal::cell);
        RestoredCells.write(cells, scalars);
        changed();
    }

    /// Sets the handler of `subscription`, which the round trip kept by identity, to `handler` (R2-S2); cancels
    /// it if `handler` is `null`.
    void setHandler(Subscription subscription, @Nullable FunctionValue handler) {
        journal.handler(subscription, handler == null);
        if (handler == null) {
            subscription.cancelUncounted();
        } else {
            subscription.replaceHandler(handler);
        }
        changed();
    }

    /// Removes the declared handlers of the installation `installation`, whose module the reload replaces, from
    /// every registry.
    void removeDeclaredHandlers(long installation) {
        for (var registry : runtime.events().registries()) {
            // Each replaced module's removal scans the registry's entries.
            SaveWork.charge(registry.entries().length);
            registry.removeDeclaredHandlers(installation);
        }
        changed();
    }

    /// Registers the declared handlers of `module`, at its position (phase 3).
    void registerHandlers(RestoredModule module) {
        runtime.registerRestoredHandlers(module);
        changed();
    }

    /// Recounts the counts from the VM's roots, once the switch attached the round trip's state.
    void recount() {
        runtime.entryState().recount();
        changed();
    }

    /// Replaces the interface of the module of its name, which the reload replaced, with `moduleInterface`, its
    /// new version's (phase 3).
    void replaceInterface(ModuleInterface moduleInterface) {
        runtime.globals().replaceModuleInterface(moduleInterface);
        changed();
    }

    /// Adds `moduleInterface`, the interface of an addition of the reload (phase 3).
    void addInterface(ModuleInterface moduleInterface) {
        runtime.globals().addModuleInterface(moduleInterface);
        changed();
    }

    private static void changed() {
        RuntimeHooks.reach(RuntimeHooks.RELOAD_SWITCH);
    }
}
