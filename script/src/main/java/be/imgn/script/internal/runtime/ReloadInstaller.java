package be.imgn.script.internal.runtime;

import be.imgn.script.Migration;
import be.imgn.script.Mismatch;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.compiler.CompilationResult;
import be.imgn.script.internal.runtime.HostCalls.ExportedCall;
import be.imgn.script.internal.runtime.VmRuntime.RestoredModule;
import be.imgn.script.internal.runtime.support.FunctionSlot;
import be.imgn.script.internal.save.IdentityTable;
import be.imgn.script.internal.save.SavedFunction;
import be.imgn.script.internal.save.evolution.DetachedState;
import be.imgn.script.internal.save.evolution.StateMatcher;
import be.imgn.script.internal.semantics.CompilingModule;
import be.imgn.script.internal.vm.BatchModule;
import be.imgn.script.internal.vm.DefinitionFingerprint;
import be.imgn.script.internal.vm.ModuleInterface;
import be.imgn.script.internal.vm.ModuleStateSchema;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MutableCallSite;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;

/// Reloads a batch of modules into a live VM (milestone 7 design 11), in three phases:
///
/// 1. **Prepare**, while every use of the VM is refused (SP3): check the installed importers outside the batch
///    (HR3), the batch (HR4) and what the reload does to the global definitions ([ReloadPublications]), every
///    difference at once (R2-m9); carry the VM's script state through the round trip in identity mode against
///    the modules as they will be (11.4, HR5), asking the migration; decide what of each replaced installation
///    is kept by deep layout fingerprints (11.2); define the new units, their linkage resolved with the kept
///    cells and call sites and the entries of the paths the batch adds or changes. A failure leaves the VM
///    unchanged and usable.
/// 2. **Switch**, through [ReloadSwitch] only, the VM's modules and definitions locked: unregister the replaced
///    versions as dependants, retire the publications the reload changes or removes and invalidate the
///    redefinition switch point if it retires any (R2-S7), refresh and retarget the kept ones, put the new
///    records in the table, link the round trip's slots, retarget the kept script and host call sites and slots
///    and retire the others, take the old declared handlers out of the registries, write every module's cells
///    from the round trip, set each kept subscription's handler, then recount. The writable host variables keep
///    their values: they hold no counted object, so the round trip's values are equal to them (design 11.4).
/// 3. **Initialise**, module by module in batch order: register it as a dependant, run its new variables'
///    initialisers, or an addition's whole initialiser, register its declared handlers at its position, then
///    define its new paths and make its first replacements, and its new interface joins the definitions, as an
///    installation's does (amendment 93).
///
/// Every change of phases 2 and 3 goes through [ReloadSwitch], which records it in a [ReloadJournal] first: a
/// throwable in them rolls the VM back to what it was before phase 2, then propagates (design 11.5); the VM is then
/// usable. Only if the rollback itself fails is it left unusable.
final class ReloadInstaller {

    /// Why the VM is unusable after a rollback that failed.
    private static final String FAILED = "this VM's reload failed; create a new VM";

    private static final String RETIRED_BY_LAYOUT = "was retired by a reload: its layout changed";

    private static final String RETIRED_AS_GONE = "was retired by a reload: it is not in the current code";

    /// Where the report says a retired slot's values may be: the reload cannot tell whether Java holds one.
    private static final String HELD_BY_JAVA = "<held by Java>";

    private final VmRuntime runtime;
    private final HostEntryState entryState;
    private final List<CompilationResult> batch;
    private final Migration migration;

    ReloadInstaller(VmRuntime runtime, HostEntryState entryState, List<CompilationResult> batch, Migration migration) {
        this.runtime = runtime;
        this.entryState = entryState;
        this.batch = List.copyOf(batch);
        this.migration = migration;
    }

    /// Reloads the batch and returns the mismatches resolved otherwise than by `fail`, then the slots of named
    /// functions and lambdas retired because their function changed its layout or is no longer in the code (plan
    /// refinement 2, amendment 66).
    List<Mismatch> reload() {
        Prepared prepared;
        try {
            prepared = prepare();
            switchAndInitialise(prepared);
        } finally {
            runtime.endReload();
        }
        var report = new ArrayList<>(prepared.state().report());
        report.addAll(prepared.retired());
        return report;
    }

    private void switchAndInitialise(Prepared prepared) {
        entryState.setDefinitionsLocked(true);
        try {
            var journal = new ReloadJournal(runtime);
            var completed = false;
            try {
                var reloadSwitch = new ReloadSwitch(runtime, journal);
                switchOver(prepared, reloadSwitch);
                if (initialise(prepared, reloadSwitch)) {
                    UninitialisedReads.check(runtime);
                }
                entryState.recountIfDirty();
                completed = true;
            } finally {
                if (!completed) {
                    rollBack(prepared, journal);
                }
            }
        } finally {
            entryState.setDefinitionsLocked(false);
        }
    }

    /// Rolls the VM back with `journal`, after a throwable that then propagates; marks the VM unusable if the
    /// rollback itself throws, whose throwable then propagates instead.
    private void rollBack(Prepared prepared, ReloadJournal journal) {
        var undone = false;
        try {
            journal.rollBack(created(prepared));
            undone = true;
        } finally {
            if (!undone) {
                entryState.markFailed(FAILED);
            }
        }
    }

    /// Returns what the reload `prepared` created that the host or a snippet may have taken since phase 2: the
    /// slots of the new units' own functions and of the values the round trip made, and the call sites of the
    /// new units that are not the replaced versions' (11.2).
    private static ReloadJournal.Created created(Prepared prepared) {
        var slots = new ArrayList<FunctionSlot>();
        // Call sites have identity equality.
        var callSites = new LinkedHashMap<MutableCallSite, String>();
        var keeping = prepared.keeping();
        for (var unit : prepared.defined()) {
            var module = unit.module();
            slots.addAll(module.links().ownSlots());
            for (var site : module.links().sortedCallSites()) {
                if (!keeping.scriptSites().containsKey(site)) {
                    callSites.put(site, module.name());
                }
            }
            var calls = module.exportedFunctions();
            for (var name : new TreeSet<>(calls.keySet())) {
                if (calls.get(name) instanceof ExportedCall.Callable call
                        && !keeping.hostSites().containsKey(call.callSite())) {
                    callSites.put(call.callSite(), module.name());
                }
            }
        }
        var roundTrip = prepared.slots();
        roundTrip.pathValues().values().forEach(value -> slots.add(value.slot()));
        roundTrip.unavailableSlots().forEach(unavailable -> slots.add(unavailable.slot()));
        return new ReloadJournal.Created(slots, callSites);
    }

    // Phase 1.

    private Prepared prepare() {
        entryState.setExclusive(true);
        try {
            // The installed versions the batch replaces, by name, in batch order.
            var replaced = new LinkedHashMap<String, InstalledModule>();
            var names = new HashSet<String>();
            for (var module : batch) {
                var name = module.moduleName();
                if (!names.add(name)) {
                    throw new IllegalArgumentException("module '" + name + "' is twice in the batch");
                }
                var installed = runtime.module(name);
                if (installed != null) {
                    replaced.put(name, installed);
                }
            }
            var publications = new ReloadPublications(runtime, batch, replaced);
            requireCurrentDefinitions(replaced, publications);
            runtime.beginReload(publications);
            return prepareState(replaced, publications);
        } finally {
            entryState.setExclusive(false);
        }
    }

    /// Checks the installed modules outside the batch that use a replaced module against the new interfaces
    /// (HR3), the batch against the VM as it will be (HR4), and what `publications` decides of the global
    /// definitions (11.2), and throws every difference in one exception (R2-m9).
    private void requireCurrentDefinitions(Map<String, InstalledModule> replaced, ReloadPublications publications) {
        var differences = new ArrayList<DefinitionFingerprint.Difference>();
        // Looked up only: the new interface of each replaced module.
        var interfaces = new HashMap<String, ModuleInterface>();
        for (var module : batch) {
            if (replaced.containsKey(module.moduleName())) {
                interfaces.put(module.moduleName(), interfaceOf(module));
            }
        }
        for (var installed : runtime.modules()) {
            if (names().contains(installed.name())) {
                continue;
            }
            for (var use : installed.compiled().interfaceUses()) {
                var newInterface = interfaces.get(use.module());
                if (newInterface == null) {
                    continue;
                }
                var current = newInterface.fingerprint(use.key());
                if (current == null) {
                    differences.add(new DefinitionFingerprint.Difference(
                            use.name(),
                            "module '" + installed.name() + "' uses '" + use.name()
                                    + "', which the reload removes; reload '" + installed.name() + "' with it"));
                } else if (use.differenceFrom(current, "module") != null) {
                    differences.add(new DefinitionFingerprint.Difference(
                            use.name(),
                            "module '" + installed.name() + "' uses '" + use.name()
                                    + "', whose layout changed in the reload; reload '" + installed.name()
                                    + "' with it"));
                }
            }
        }
        var modules = new ArrayList<BatchModule>();
        for (var module : batch) {
            modules.add(new BatchModule(
                    module.moduleName(),
                    interfaceOf(module),
                    module.linkedModules(),
                    module.interfaceUses(),
                    module.dependencies(),
                    module.publications(),
                    module.publicationUses()));
        }
        differences.addAll(runtime.globals().reloadDifferences(modules, replaced.keySet()));
        publications.plan(differences);
        if (!differences.isEmpty()) {
            var messages = new ArrayList<String>();
            differences.forEach(difference -> messages.add(difference.message()));
            throw ApiAccess.factory()
                    .newDefinitionsChangedException(differences.getFirst().name(), String.join("\n", messages));
        }
    }

    private Set<String> names() {
        var names = new HashSet<String>();
        batch.forEach(module -> names.add(module.moduleName()));
        return names;
    }

    /// Carries the state through the round trip, decides what each replaced installation keeps, and defines the
    /// new units, making the entries of the paths `publications` adds as each is defined.
    private Prepared prepareState(Map<String, InstalledModule> replaced, ReloadPublications publications) {
        // The modules as they will be, in position order, and the installed ones the reload keeps, by name.
        var modules = new ArrayList<CompilationResult>();
        var kept = new LinkedHashMap<String, InstalledModule>();
        // Looked up only.
        var batchByName = new HashMap<String, CompilationResult>();
        batch.forEach(module -> batchByName.put(module.moduleName(), module));
        for (var installed : runtime.modules()) {
            var replacement = batchByName.get(installed.name());
            if (replacement == null) {
                kept.put(installed.name(), installed);
                modules.add(installed.compiled());
            } else {
                modules.add(replacement);
            }
        }
        // Looked up only: the installation number of each module of the batch.
        var installations = new HashMap<String, Long>();
        var last = runtime.lastInstallation();
        for (var module : batch) {
            var old = replaced.get(module.moduleName());
            if (old == null) {
                modules.add(module);
                last++;
                installations.put(module.moduleName(), last);
            } else {
                installations.put(module.moduleName(), old.installation());
            }
        }
        var identities = new IdentityTable();
        var bytes = runtime.roundTrip(identities);
        var slots = runtime.reloadSlots(kept, publications);
        publications.useSlots(slots);
        var state = StateMatcher.decodeReload(bytes, modules, slots, migration, identities);
        var initialisers = initialisersOf(state, modules);
        // Looked up only: the links of each module of the batch, which its units and the others' link.
        var batchLinks = new HashMap<String, ModuleLinks>();
        batch.forEach(module -> batchLinks.put(module.moduleName(), slots.links(module.moduleName())));
        var keeping = new Keeping();
        for (var entry : replaced.entrySet()) {
            var module = Objects.requireNonNull(batchByName.get(entry.getKey()), "a replacement");
            seed(entry.getValue(), slots.links(entry.getKey()), schemaOf(module), initialisers, keeping);
        }
        var defined = new ArrayList<RestoredModule>();
        for (var module : batch) {
            var name = module.moduleName();
            var unit = runtime.defineReloaded(
                    module,
                    Objects.requireNonNull(batchLinks.get(name), "the links of a module of the batch"),
                    Objects.requireNonNull(installations.get(name), "an installation"),
                    batchLinks);
            publications.defined(unit);
            var old = replaced.get(name);
            defined.add(old == null ? unit : keepHostCalls(old, unit, keeping));
        }
        for (var entry : replaced.entrySet()) {
            var unit = definedNamed(defined, entry.getKey());
            decideCallSites(entry.getValue(), unit, keeping);
            decideSlots(entry.getValue(), unit, keeping);
        }
        return new Prepared(slots, state, defined, replaced, initialisers, keeping, publications, last);
    }

    /// Returns, for each kept saved module, by name, its variables without a value from the round trip, in
    /// declaration order: new ones, and those a resolution reset. An addition has no entry: its whole
    /// initialiser runs.
    ///
    /// @throws IllegalStateException if such a variable has no initialiser that completes
    private static Map<String, List<ModuleStateSchema.Variable>> initialisersOf(
            DetachedState state, List<CompilationResult> modules) {
        // Looked up only, never iterated.
        var initialisers = new HashMap<String, List<ModuleStateSchema.Variable>>();
        for (var values : state.modules()) {
            var restoredNames = new HashSet<String>();
            values.variables().forEach(variable -> restoredNames.add(variable.name()));
            var pending = new ArrayList<ModuleStateSchema.Variable>();
            for (var variable : schemaOf(moduleNamed(modules, values.name())).variables()) {
                if (restoredNames.contains(variable.name())) {
                    continue;
                }
                if (!variable.hasInitializer()) {
                    throw new IllegalStateException("module '" + values.name() + "': the variable '"
                            + variable.name() + "' has no initialiser that completes, so a reload cannot initialise"
                            + " it");
                }
                pending.add(variable);
            }
            initialisers.put(values.name(), pending);
        }
        return initialisers;
    }

    /// Gives `links`, those of the new version of `old`, whose state schema is `schema`, the cells of `old` whose
    /// variable keeps its name and deep fingerprint, except those of the variables phase 3 initialises,
    /// `initialisers` by module, and the script call sites of `old` whose function keeps its identity, deep
    /// fingerprint and type (11.2), recording the call sites in `keeping`.
    private static void seed(
            InstalledModule old,
            ModuleLinks links,
            ModuleStateSchema schema,
            Map<String, List<ModuleStateSchema.Variable>> initialisers,
            Keeping keeping) {
        seedCells(old, links, schema, initialisers.getOrDefault(old.name(), List.of()));
        seedCallSites(old, links, schema, keeping);
    }

    private static void seedCells(
            InstalledModule old,
            ModuleLinks links,
            ModuleStateSchema schema,
            List<ModuleStateSchema.Variable> initialised) {
        var oldLinks = old.links();
        for (var variable : schema.variables()) {
            var oldVariable = variableNamed(old.schema(), variable.name());
            // A variable phase 3 initialises gets new cells, which no class resolved before: the old version's
            // classes, and the importers outside the batch, hold the old cells (plan amendment 145).
            if (oldVariable == null
                    || initialised.contains(variable)
                    || oldVariable.layoutFingerprint() != variable.layoutFingerprint()
                    || !oldVariable.cellNames().equals(variable.cellNames())) {
                continue;
            }
            for (var cellName : variable.cellNames()) {
                var cell = oldLinks.existingCell(cellName);
                if (cell != null) {
                    links.addCell(cellName, cell);
                }
            }
        }
    }

    private static void seedCallSites(
            InstalledModule old, ModuleLinks links, ModuleStateSchema schema, Keeping keeping) {
        for (var entry : old.links().callSites().entrySet()) {
            var oldFunction = functionWithMethod(old.schema(), entry.getKey());
            var function = oldFunction == null ? null : namedFunction(schema, oldFunction.identity());
            if (oldFunction != null
                    && function != null
                    && function.exported()
                    && sameLayout(oldFunction, function)
                    && function.method()
                            .descriptor()
                            .equals(oldFunction.method().descriptor())) {
                links.adoptCallSite(function.method().name(), entry.getValue());
                keeping.scriptSites().put(entry.getValue(), function.method());
            } else {
                keeping.retiredSites().put(entry.getValue(), old.name());
            }
        }
    }

    private static boolean sameLayout(ModuleStateSchema.NamedFunction old, ModuleStateSchema.NamedFunction current) {
        return old.layoutFingerprint() == current.layoutFingerprint()
                && old.type().equals(current.type());
    }

    private static boolean sameLayout(ModuleStateSchema.Lambda old, ModuleStateSchema.Lambda current) {
        return old.layoutFingerprint() == current.layoutFingerprint()
                && old.type().equals(current.type())
                && FunctionConstants.layoutOf(old.captureLayout())
                        .sameAs(FunctionConstants.layoutOf(current.captureLayout()));
    }

    /// Returns `unit` with the host call sites of `old` it keeps (11.2): the exported functions whose identity,
    /// deep fingerprint and type are unchanged keep their call site, which `vm.function` handles hold, retargeted
    /// in the switch; the others' are retired.
    private static RestoredModule keepHostCalls(InstalledModule old, RestoredModule unit, Keeping keeping) {
        var module = unit.module();
        var calls = new HashMap<>(module.exportedFunctions());
        for (var entry : old.exportedFunctions().entrySet()) {
            if (!(entry.getValue() instanceof ExportedCall.Callable oldCall)) {
                continue;
            }
            var oldSite = oldCall.callSite();
            var identity = FunctionIdentity.function(old.name(), entry.getKey());
            var oldFunction = namedFunction(old.schema(), identity);
            var function = namedFunction(module.schema(), identity);
            if (calls.get(entry.getKey()) instanceof ExportedCall.Callable newCall
                    && oldFunction != null
                    && function != null
                    && sameLayout(oldFunction, function)
                    && oldSite.type().equals(newCall.callSite().type())) {
                keeping.hostSites().put(oldSite, newCall.callSite().getTarget());
                calls.put(entry.getKey(), oldCall);
            } else {
                keeping.retiredSites().put(oldSite, old.name());
            }
        }
        var record = new InstalledModule(
                module.name(),
                module.loader(),
                calls,
                module.rootCells(),
                module.links(),
                module.schema(),
                module.installation(),
                module.state(),
                module.compiled());
        return new RestoredModule(unit.compiled(), record, unit.linkageTable());
    }

    /// Resolves the targets of the script call sites `keeping` keeps of `old`, now that `unit`, its new version,
    /// is defined; one whose type would change is retired instead.
    private static void decideCallSites(InstalledModule old, RestoredModule unit, Keeping keeping) {
        var links = unit.module().links();
        for (var entry : old.links().callSites().entrySet()) {
            var method = keeping.scriptSites().get(entry.getValue());
            if (method == null) {
                continue;
            }
            var target = links.methodOf(method);
            if (target.type().equals(entry.getValue().type())) {
                keeping.siteTargets().put(entry.getValue(), target);
            } else {
                keeping.retiredSites().put(entry.getValue(), old.name());
            }
        }
    }

    /// Decides the fate of each slot of `old` (11.2): one whose identity names, in `unit`, a function with the
    /// same deep fingerprint, type and capture layout is kept, retargeted to it; any other, and every declared
    /// handler's, is retired. A retired slot of a named function or lambda is reported, since Java may hold its
    /// values (plan refinement 2): its function changed its layout, or is not in the new code, as a lambda whose
    /// body changed is not (amendment 66).
    private static void decideSlots(InstalledModule old, RestoredModule unit, Keeping keeping) {
        var oldSchema = old.schema();
        var schema = unit.module().schema();
        var links = unit.module().links();
        for (var function : oldSchema.functions()) {
            var value = old.links().existingValue(function.identity());
            if (value == null) {
                continue;
            }
            var current = namedFunction(schema, function.identity());
            var target = current == null || !sameLayout(function, current)
                    ? null
                    : links.tableTarget(current.identity(), schema);
            decide(value.slot(), target, retirement(current != null), oldSchema, keeping);
        }
        decideLambdaSlots(old, unit, keeping);
        for (var handler : oldSchema.handlers()) {
            var value = old.links().existingValue(handler.identity());
            if (value != null) {
                decide(value.slot(), null, null, oldSchema, keeping);
            }
        }
    }

    private static void decideLambdaSlots(InstalledModule old, RestoredModule unit, Keeping keeping) {
        var oldSchema = old.schema();
        var schema = unit.module().schema();
        var links = unit.module().links();
        for (var lambda : oldSchema.lambdas()) {
            var value = old.links().existingValue(lambda.identity());
            var slot = value != null ? value.slot() : old.links().lambdaSlots().get(lambda.identity());
            if (slot == null) {
                continue;
            }
            var current = lambdaOf(schema, lambda.identity());
            var target = current == null || !sameLayout(lambda, current)
                    ? null
                    : links.tableTarget(current.identity(), schema);
            decide(slot, target, retirement(current != null), oldSchema, keeping);
        }
    }

    /// Returns the reason the report gives for a retired slot of a named function or lambda whose identity the new
    /// code has, `inTheCode`, or not.
    private static String retirement(boolean inTheCode) {
        return inTheCode ? RETIRED_BY_LAYOUT : RETIRED_AS_GONE;
    }

    /// Keeps `slot`, retargeted to `target`, if `target` is of its type; retires it otherwise, and reports it with
    /// `retirement` as the reason, unless that is `null`.
    private static void decide(
            FunctionSlot slot,
            @Nullable SlotTarget target,
            @Nullable String retirement,
            ModuleStateSchema oldSchema,
            Keeping keeping) {
        if (!slot.isLinked() || slot.isRetired()) {
            return;
        }
        if (target != null && target.type().equals(slot.target().type())) {
            keeping.keptSlots().put(slot, target);
            return;
        }
        var chain = SavedFunction.chainIn(oldSchema, slot.identity());
        keeping.retiredSlots().put(slot, chain);
        if (retirement != null && chain != null) {
            var function = chain.getFirst();
            keeping.retired()
                    .add(new Mismatch.FunctionMissing(
                            slot.identity().module() + "." + slot.displayText(),
                            CompilingModule.nameOutsideEveryModule(function.type()),
                            retirement,
                            HELD_BY_JAVA));
        }
    }

    // Phase 2.

    private void switchOver(Prepared prepared, ReloadSwitch reloadSwitch) {
        for (var old : prepared.replaced().values()) {
            reloadSwitch.removeDependant(old.name(), old.compiled().dependencies());
        }
        prepared.publications().switchOver(reloadSwitch);
        var slots = prepared.slots();
        reloadSwitch.addPathValues(slots.pathValues());
        for (var unit : prepared.defined()) {
            reloadSwitch.putModule(unit.module());
        }
        reloadSwitch.setLastInstallation(prepared.lastInstallation());
        reloadSwitch.link(slots, prepared.defined());
        var keeping = prepared.keeping();
        keeping.siteTargets().forEach(reloadSwitch::retarget);
        keeping.hostSites().forEach(reloadSwitch::retarget);
        for (var entry : keeping.retiredSites().entrySet()) {
            var site = entry.getKey();
            reloadSwitch.retarget(site, FunctionSlot.unavailableTarget(site.type(), entry.getValue()));
        }
        for (var entry : keeping.keptSlots().entrySet()) {
            var slot = entry.getKey();
            reloadSwitch.rebind(slot, slot.identity(), entry.getValue());
        }
        for (var entry : keeping.retiredSlots().entrySet()) {
            var slot = entry.getKey();
            reloadSwitch.retire(slot, slot.identity().module(), entry.getValue());
        }
        for (var old : prepared.replaced().values()) {
            reloadSwitch.removeDeclaredHandlers(old.installation());
        }
        var state = prepared.state();
        for (var values : state.modules()) {
            var module = Objects.requireNonNull(runtime.module(values.name()), "a module of the round trip");
            for (var value : values.variables()) {
                var variable = Objects.requireNonNull(
                        variableNamed(module.schema(), value.name()), "a variable of the round trip");
                var cells = new ArrayList<>();
                variable.cellNames()
                        .forEach(cellName -> cells.add(module.links().cell(cellName)));
                reloadSwitch.write(cells, value.scalars());
            }
        }
        for (var subscription : state.keptSubscriptions()) {
            reloadSwitch.setHandler(subscription.subscription(), subscription.handler());
        }
        reloadSwitch.recount();
    }

    // Phase 3.

    /// Phase 3; returns whether any initialiser ran. A use of a variable whose initialiser has not run, in any
    /// unit, fails the reload ([PendingVariables]).
    private boolean initialise(Prepared prepared, ReloadSwitch reloadSwitch) {
        var ran = false;
        var pending = new PendingVariables();
        for (var unit : prepared.defined()) {
            var module = unit.module();
            var variables = prepared.initialisers().get(module.name());
            ran |= variables == null || !variables.isEmpty();
            pending.add(module, variables == null ? module.schema().variables() : variables);
        }
        pending.bindDuring(() -> {
            for (var unit : prepared.defined()) {
                initialise(prepared, reloadSwitch, unit, pending);
            }
        });
        return ran;
    }

    private void initialise(
            Prepared prepared, ReloadSwitch reloadSwitch, RestoredModule unit, PendingVariables pending) {
        var module = unit.module();
        var name = module.name();
        reloadSwitch.addDependant(name, unit.compiled().dependencies());
        UninitialisedReads.initialise(module, prepared.initialisers().get(name), entryState, pending);
        reloadSwitch.registerHandlers(unit);
        prepared.publications().publish(name, reloadSwitch);
        // The interface joins with the paths, as an installation's does, so that a snippet compiled from here
        // on finds the fingerprint of each publication it uses.
        var moduleInterface = interfaceOf(unit.compiled());
        if (prepared.replaced().containsKey(name)) {
            reloadSwitch.replaceInterface(moduleInterface);
        } else {
            reloadSwitch.addInterface(moduleInterface);
        }
        reloadSwitch.markInstalled(name);
    }

    // Lookups.

    private static ModuleInterface interfaceOf(CompilationResult module) {
        return Objects.requireNonNull(module.moduleInterface(), "moduleInterface");
    }

    private static ModuleStateSchema schemaOf(CompilationResult module) {
        return Objects.requireNonNull(module.stateSchema(), "stateSchema");
    }

    private static CompilationResult moduleNamed(List<CompilationResult> modules, String name) {
        for (var module : modules) {
            if (module.moduleName().equals(name)) {
                return module;
            }
        }
        throw new IllegalStateException("no module named '" + name + "' in the reload");
    }

    private static RestoredModule definedNamed(List<RestoredModule> defined, String name) {
        for (var unit : defined) {
            if (unit.module().name().equals(name)) {
                return unit;
            }
        }
        throw new IllegalStateException("no module named '" + name + "' in the batch");
    }

    private static ModuleStateSchema.@Nullable Variable variableNamed(ModuleStateSchema schema, String name) {
        for (var variable : schema.variables()) {
            if (variable.name().equals(name)) {
                return variable;
            }
        }
        return null;
    }

    private static ModuleStateSchema.@Nullable NamedFunction namedFunction(
            ModuleStateSchema schema, FunctionIdentity identity) {
        for (var function : schema.functions()) {
            if (function.identity().equals(identity)) {
                return function;
            }
        }
        return null;
    }

    private static ModuleStateSchema.@Nullable NamedFunction functionWithMethod(
            ModuleStateSchema schema, String methodName) {
        for (var function : schema.functions()) {
            if (function.method().name().equals(methodName)) {
                return function;
            }
        }
        return null;
    }

    private static ModuleStateSchema.@Nullable Lambda lambdaOf(ModuleStateSchema schema, FunctionIdentity identity) {
        for (var lambda : schema.lambdas()) {
            if (lambda.identity().equals(identity)) {
                return lambda;
            }
        }
        return null;
    }

    /// What the reload keeps and retires of the replaced installations, decided in phase 1, each map in the order
    /// of the decisions, so that phase 2 is deterministic; call sites and slots have identity equality.
    ///
    /// @param scriptSites the new method of each script call site kept, before its target is resolved
    /// @param siteTargets the new target of each script call site kept
    /// @param hostSites the new target of each host call site kept
    /// @param retiredSites each call site retired, with the module its trap names
    /// @param keptSlots the new target of each slot kept
    /// @param retiredSlots each slot retired, with the description of its function, if the old schema has one
    /// @param retired the report's entries of the slots of named functions and lambdas retired
    private record Keeping(
            Map<MutableCallSite, ModuleStateSchema.MethodRef> scriptSites,
            Map<MutableCallSite, MethodHandle> siteTargets,
            Map<MutableCallSite, MethodHandle> hostSites,
            Map<MutableCallSite, String> retiredSites,
            Map<FunctionSlot, SlotTarget> keptSlots,
            Map<FunctionSlot, @Nullable List<SavedFunction>> retiredSlots,
            List<Mismatch> retired) {

        Keeping() {
            this(
                    new LinkedHashMap<>(),
                    new LinkedHashMap<>(),
                    new LinkedHashMap<>(),
                    new LinkedHashMap<>(),
                    new LinkedHashMap<>(),
                    new LinkedHashMap<>(),
                    new ArrayList<>());
        }
    }

    /// What phase 1 prepared.
    ///
    /// @param slots the slots and values the round trip binds through
    /// @param state the state, built detached
    /// @param defined the new units of the batch, in batch order
    /// @param replaced the installed versions the batch replaces, by name
    /// @param initialisers the variables to initialise of each kept module, by name
    /// @param keeping what the reload keeps and retires of the replaced installations
    /// @param publications what the reload does to the global definitions
    /// @param lastInstallation the number of the last installation, an addition's or the VM's
    private record Prepared(
            RestoreSlots slots,
            DetachedState state,
            List<RestoredModule> defined,
            Map<String, InstalledModule> replaced,
            Map<String, List<ModuleStateSchema.Variable>> initialisers,
            Keeping keeping,
            ReloadPublications publications,
            long lastInstallation) {

        List<Mismatch> retired() {
            return keeping.retired();
        }
    }
}
