package be.imgn.script.internal.runtime;

import be.imgn.script.Migration;
import be.imgn.script.Mismatch;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.compiler.CompilationResult;
import be.imgn.script.internal.runtime.VmRuntime.RestoredModule;
import be.imgn.script.internal.runtime.support.Subscription;
import be.imgn.script.internal.save.SaveWork;
import be.imgn.script.internal.save.evolution.DetachedState;
import be.imgn.script.internal.save.evolution.StateMatcher;
import be.imgn.script.internal.vm.BatchModule;
import be.imgn.script.internal.vm.ModuleStateSchema;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// Restores a save into a VM in which no module was ever installed (milestone 7 design 10.1), in four phases:
///
/// 1. **Prepare**, while every use of the VM is refused (SP3): check the modules against the VM's definitions,
///    every difference at once (R2-m9), a module the save lists replacing functions without the VM's permission,
///    which the saved VM gave; match the save to them and build its state detached, asking the migration
///    ([StateMatcher]). A failure leaves the VM unchanged and usable.
/// 2. **Switch**, the VM's modules and definitions locked from here on: install the modules in list order without
///    their initialisers, their new paths published, then make their replacements in installation order, so
///    that the replacement in force is the saved VM's; link the slots the state's function values hold, write the
///    cells, the saved host variables, the host arrays and the generator, then recount, so that scripts run on
///    exact counts.
/// 3. **Initialise**, module by module in list order: its new variables' initialisers, or a new module's whole
///    initialiser, then its declared handlers and its restored subscriptions, listed at their saved positions.
/// 4. **Commit**: the modules' interfaces join the definitions, and the next installation takes the number after
///    the highest position (10.2, R2-m2).
///
/// There is no rollback (10.3): a throwable in phases 2 to 4 leaves the VM unusable.
final class StateRestorer {

    private static final String FAILED = "this VM's restore failed; create a new VM";

    private final VmRuntime runtime;
    private final HostEntryState entryState;
    private final byte[] bytes;
    private final Set<String> savedModules;
    private final List<CompilationResult> modules;
    private final Migration migration;

    StateRestorer(
            VmRuntime runtime,
            HostEntryState entryState,
            byte[] bytes,
            List<String> savedModules,
            List<CompilationResult> modules,
            Migration migration) {
        this.runtime = runtime;
        this.entryState = entryState;
        this.bytes = bytes;
        this.savedModules = Set.copyOf(savedModules);
        this.modules = List.copyOf(modules);
        this.migration = migration;
    }

    /// Restores the save and returns the mismatches resolved otherwise than by `fail`.
    List<Mismatch> restore() {
        var prepared = prepare();
        var completed = false;
        entryState.setDefinitionsLocked(true);
        try {
            var restored = attach(prepared);
            if (initialise(prepared, restored)) {
                UninitialisedReads.check(runtime);
            }
            runtime.commitRestore(prepared.highestInstallation());
            entryState.recountIfDirty();
            completed = true;
        } finally {
            entryState.setDefinitionsLocked(false);
            if (!completed) {
                entryState.markFailed(FAILED);
            }
        }
        return prepared.state().report();
    }

    /// Phase 1: checks the modules and builds the state, the VM refusing every use meanwhile.
    private Prepared prepare() {
        entryState.setExclusive(true);
        try {
            requireCurrentDefinitions();
            var slots = runtime.restoreSlots();
            var state = StateMatcher.decode(bytes, modules, slots, migration);
            var installations = installationsOf(state);
            return new Prepared(slots, state, installations, initialisersOf(state), installations.size());
        } finally {
            entryState.setExclusive(false);
        }
    }

    /// Checks the modules as their installations would, each once those before it are installed, and throws every
    /// difference in one exception (R2-m9).
    private void requireCurrentDefinitions() {
        var names = new HashSet<String>();
        var batch = new ArrayList<BatchModule>();
        for (var module : modules) {
            if (!names.add(module.moduleName())) {
                throw new IllegalArgumentException("module '" + module.moduleName() + "' is twice in the list");
            }
            batch.add(new BatchModule(
                    module.moduleName(),
                    Objects.requireNonNull(module.moduleInterface(), "moduleInterface"),
                    module.linkedModules(),
                    module.interfaceUses(),
                    module.dependencies(),
                    module.publications(),
                    module.publicationUses()));
        }
        var differences = runtime.globals().batchDifferences(batch, savedModules);
        if (!differences.isEmpty()) {
            var messages = new ArrayList<String>();
            differences.forEach(difference -> messages.add(difference.message()));
            throw ApiAccess.factory()
                    .newDefinitionsChangedException(differences.getFirst().name(), String.join("\n", messages));
        }
    }

    /// Returns the installation number of each module, by name: the kept saved modules their positions, from 1
    /// in saved order, the new ones the positions after them, in list order (design 10.2).
    private Map<String, Long> installationsOf(DetachedState state) {
        // Looked up only, never iterated.
        var installations = new HashMap<String, Long>();
        var position = 0L;
        for (var kept : state.modules()) {
            position++;
            installations.put(kept.name(), position);
        }
        for (var module : modules) {
            if (!installations.containsKey(module.moduleName())) {
                position++;
                installations.put(module.moduleName(), position);
            }
        }
        return installations;
    }

    /// Returns, for each kept saved module, by name, its variables without a restored value, in declaration
    /// order: new ones, and those a resolution reset. A new module has no entry: its whole initialiser runs.
    ///
    /// @throws IllegalStateException if such a variable has no initialiser that completes
    private Map<String, List<ModuleStateSchema.Variable>> initialisersOf(DetachedState state) {
        // Looked up only, never iterated.
        var initialisers = new HashMap<String, List<ModuleStateSchema.Variable>>();
        for (var kept : state.modules()) {
            var restoredNames = new HashSet<String>();
            kept.variables().forEach(variable -> restoredNames.add(variable.name()));
            var pending = new ArrayList<ModuleStateSchema.Variable>();
            for (var variable : schemaOf(kept.name()).variables()) {
                if (restoredNames.contains(variable.name())) {
                    continue;
                }
                if (!variable.hasInitializer()) {
                    throw new IllegalStateException("module '" + kept.name() + "': the variable '" + variable.name()
                            + "' has no initialiser that completes, so a restore cannot initialise it");
                }
                pending.add(variable);
            }
            initialisers.put(kept.name(), pending);
        }
        return initialisers;
    }

    private ModuleStateSchema schemaOf(String moduleName) {
        for (var module : modules) {
            if (module.moduleName().equals(moduleName)) {
                return Objects.requireNonNull(module.stateSchema(), "stateSchema");
            }
        }
        throw new IllegalStateException("no restoring module named '" + moduleName + "'");
    }

    /// Phase 2: installs the modules without their initialisers and attaches the state.
    private List<RestoredModule> attach(Prepared prepared) {
        var slots = prepared.slots();
        runtime.beginRestore(slots.pathValues());
        var restored = new ArrayList<RestoredModule>();
        for (var module : modules) {
            var name = module.moduleName();
            restored.add(runtime.attachRestored(module, slots.links(name), prepared.installation(name)));
        }
        var byInstallation = new ArrayList<>(restored);
        byInstallation.sort(Comparator.comparingLong(module -> module.module().installation()));
        byInstallation.forEach(runtime::replaceRestored);
        RestoredLinks.link(runtime, slots, restored);
        var state = prepared.state();
        writeModuleVariables(state, restored);
        writeHostVariables(state);
        for (var hostArray : state.hostArrays()) {
            var binding = Objects.requireNonNull(runtime.hostArrays().get(hostArray.name()), "a saved host array");
            binding.restoreContents(hostArray.length(), hostArray.columns());
        }
        runtime.random().restoreState(state.generator());
        for (var registry : state.registries()) {
            var eventRegistry = runtime.events().registry(registry.eventPath());
            for (var subscription : registry.subscriptions()) {
                eventRegistry.continueAfter(subscription);
                runtime.pendingSubscriptions().add(subscription);
            }
        }
        entryState.recount();
        return restored;
    }

    private static void writeModuleVariables(DetachedState state, List<RestoredModule> restored) {
        for (var values : state.modules()) {
            var module = moduleNamed(restored, values.name());
            for (var value : values.variables()) {
                var variable = variableNamed(module.schema(), value.name());
                var cells = new ArrayList<>();
                variable.cellNames()
                        .forEach(cellName -> cells.add(module.links().cell(cellName)));
                RestoredCells.write(cells, value.scalars());
            }
        }
    }

    private void writeHostVariables(DetachedState state) {
        for (var value : state.hostVariables()) {
            var entry = runtime.globals().variable(value.path());
            var cells = entry.scalarCells().isEmpty() ? List.of(entry.cell()) : entry.scalarCells();
            RestoredCells.write(cells, value.scalars());
        }
    }

    private static InstalledModule moduleNamed(List<RestoredModule> restored, String name) {
        for (var module : restored) {
            if (module.module().name().equals(name)) {
                return module.module();
            }
        }
        throw new IllegalStateException("no restored module named '" + name + "'");
    }

    private static ModuleStateSchema.Variable variableNamed(ModuleStateSchema schema, String name) {
        for (var variable : schema.variables()) {
            if (variable.name().equals(name)) {
                return variable;
            }
        }
        throw new IllegalStateException("module '" + schema.moduleName() + "' has no variable '" + name + "'");
    }

    /// Phase 3: per module in list order, its new initialisers, then its handlers and restored subscriptions;
    /// returns whether any initialiser ran. A use of a variable whose initialiser has not run, in any module,
    /// fails the restore ([PendingVariables]).
    private boolean initialise(Prepared prepared, List<RestoredModule> restored) {
        var ran = false;
        var pending = new PendingVariables();
        for (var module : restored) {
            var installed = module.module();
            var variables = prepared.initialisersOf(installed.name());
            ran |= variables == null || !variables.isEmpty();
            pending.add(installed, variables == null ? installed.schema().variables() : variables);
        }
        pending.bindDuring(() -> {
            for (var module : restored) {
                var installed = module.module();
                var name = installed.name();
                UninitialisedReads.initialise(installed, prepared.initialisersOf(name), entryState, pending);
                runtime.registerRestoredHandlers(module);
                listSubscriptions(prepared.state(), name);
                runtime.markRestoredInstalled(name);
            }
        });
        return ran;
    }

    /// Lists the restored subscriptions the module `owner` owns in their registries, at their saved positions;
    /// one an initialiser cancelled through a handle stays out.
    private void listSubscriptions(DetachedState state, String owner) {
        for (var registry : state.registries()) {
            var eventRegistry = runtime.events().registry(registry.eventPath());
            var subscriptions = registry.subscriptions();
            // Each module's listing scans every restored subscription: a factor of the modules restored.
            SaveWork.charge(subscriptions.size());
            var listed = new Subscription[subscriptions.size()];
            var count = 0;
            for (var subscription : subscriptions) {
                if (subscription.owner().equals(owner)) {
                    runtime.pendingSubscriptions().remove(subscription);
                    if (!subscription.isCancelled()) {
                        listed[count++] = subscription;
                    }
                }
            }
            if (count > 0) {
                // All at once: one by one, each would copy the registry's array, quadratic in a save's entries.
                eventRegistry.attachAll(listed, count);
            }
        }
    }

    /// What phase 1 prepared.
    ///
    /// @param slots the slots and values the state binds through
    /// @param state the state, built detached
    /// @param installations the installation number of each module, by name
    /// @param initialisers the variables to initialise of each kept saved module, by name
    /// @param highestInstallation the highest installation number
    private record Prepared(
            RestoreSlots slots,
            DetachedState state,
            Map<String, Long> installations,
            Map<String, List<ModuleStateSchema.Variable>> initialisers,
            long highestInstallation) {

        long installation(String moduleName) {
            return Objects.requireNonNull(installations.get(moduleName), "the installation of a module");
        }

        @Nullable
        List<ModuleStateSchema.Variable> initialisersOf(String moduleName) {
            return initialisers.get(moduleName);
        }
    }
}
