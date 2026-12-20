package be.imgn.script.internal.vm;

import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.runtime.support.ModuleIndex;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.vm.Signature.CallableSignature;
import be.imgn.script.internal.vm.Signature.ClassSignature;
import be.imgn.script.internal.vm.Signature.ConstantSignature;
import be.imgn.script.internal.vm.Signature.FunctionSignature;
import be.imgn.script.internal.vm.Signature.HostArraySignature;
import be.imgn.script.internal.vm.Signature.PublishedSignature;
import be.imgn.script.internal.vm.Signature.ScriptFunctionSignature;
import be.imgn.script.internal.vm.Signature.StructSignature;
import be.imgn.script.internal.vm.Signature.VariableSignature;
import java.lang.invoke.CallSite;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MutableCallSite;
import java.lang.invoke.SwitchPoint;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;

/// The global definitions of one VM and their state (design 3, 4, 7): the definition table compilations read,
/// with the interfaces of the installed modules (milestone 6 design 6.4), and for each definition of the VM its
/// entry: cell or call site, and dependants. Used on the VM's thread only.
///
/// The table starts with the engine's definitions (design 1.3), which have no entry here: they cannot be
/// redefined, no module registers as their dependant, and the engine holds their call sites.
///
/// It applies the redefinition rules of design 4.1. Its callers have checked the arguments: paths are valid,
/// types can hold a value, values have the type's exact boxed class, a function's target has the JVM type of
/// its signature.
public final class GlobalState {

    private final EngineDefinitions engineDefinitions;
    private final DefinitionTable table;
    private final Map<String, GlobalEntry> entries = new HashMap<>();
    private final GlobalPublications globalPublications;

    /// Valid until the next incompatible redefinition or reload that retires a publication; snippet handles guard
    /// their target with it (design 6.4).
    private SwitchPoint redefinitionSwitchPoint = new SwitchPoint();

    /// Creates the state of a VM of an engine without definitions.
    public GlobalState() {
        this(EngineDefinitions.NONE);
    }

    /// Creates the state of a VM of an engine with `engineDefinitions`.
    public GlobalState(EngineDefinitions engineDefinitions) {
        this.engineDefinitions = engineDefinitions;
        this.table = new DefinitionTable(engineDefinitions.table());
        this.globalPublications = new GlobalPublications(table, entries);
    }

    /// Returns the live definitions, for compilations on the VM's thread.
    public GlobalScope scope() {
        return table;
    }

    /// Sets the host's description of its definition at `path`, or removes it if `description` is `null`: each
    /// definition or redefinition by the host states it anew.
    public void describe(String path, @Nullable HostDescription description) {
        table.describe(path, description);
    }

    /// Returns an immutable snapshot of the definitions, for compilations on any thread.
    public GlobalScope snapshot() {
        return table.snapshot();
    }

    /// Adds the interface of a module whose initialiser has just returned, so that compilations from now on may
    /// import it (milestone 6 design 6.4).
    ///
    /// @throws IllegalStateException if a module of that name is installed
    public void addModuleInterface(ModuleInterface moduleInterface) {
        table.addModuleInterface(moduleInterface);
    }

    /// Replaces the interface of the installed module of its name with `moduleInterface`, its new version a reload
    /// installed (milestone 7 design 11.5 phase 3, amendment 93).
    public void replaceModuleInterface(ModuleInterface moduleInterface) {
        table.replaceModuleInterface(moduleInterface);
    }

    /// Permits the module `moduleName` to replace the function at `path` with a published function of the same
    /// signature (milestone 6 design 7.3), in place of any module permitted before. The permission is part of
    /// the definitions snapshot, since compilations check it.
    ///
    /// @throws IllegalArgumentException if `path` names no function this VM defines: it is not defined, is a
    ///     namespace, is a definition of the engine, or is not a function
    public void permitReplacement(String path, String moduleName) {
        globalPublications.permitReplacement(path, moduleName);
    }

    /// Returns the name of the module that owns the definition `path`, which published it or replaced it
    /// (milestone 6 design 8), or `null` for a definition of the host or the engine and for a namespace.
    ///
    /// @throws IllegalArgumentException if `path` is neither defined nor a namespace
    public @Nullable String definingModule(String path) {
        var record = table.lookup(path);
        if (record == null && !table.isNamespace(path)) {
            throw new IllegalArgumentException("'" + path + "' is not defined in the global scope");
        }
        return record == null ? null : record.module();
    }

    /// Checks that the module `moduleName` may publish `publications` now (milestone 6 design 7.2, 7.3): each
    /// new path is still free, each replaced function still permitted to it with the signature it was compiled
    /// against.
    ///
    /// @throws be.imgn.script.DefinitionsChangedException naming the first path, in `publications`' order, that
    ///     was defined or reserved since, or whose permission or signature changed
    public void validatePublications(String moduleName, List<Publication> publications) {
        globalPublications.validate(moduleName, publications);
    }

    /// Reserves the paths of `publications` for the module `moduleName` while its initialiser runs: neither the
    /// host nor another module can define them meanwhile.
    public void reservePublications(String moduleName, List<Publication> publications) {
        globalPublications.reserve(moduleName, publications);
    }

    /// Frees the paths the module `moduleName` reserved, whose installation failed (milestone 6 design 2.5 rule
    /// 4).
    public void releasePublications(String moduleName) {
        globalPublications.release(moduleName);
    }

    /// Defines the publications of a module whose initialiser has returned and whose interface is
    /// `moduleInterface` (milestone 6 design 7.2, 7.3), with the targets and cells `links` gives: they are
    /// visible to the compilations that start from now on.
    public void publish(ModuleInterface moduleInterface, List<Publication> publications, PublicationLinks links) {
        globalPublications.publish(moduleInterface, publications, links);
    }

    /// Checks that each of `uses`, the fingerprints of the publications of other modules a module uses as it was
    /// compiled against them, by path (milestone 6 design 6.5, 7.2), is still a publication with an equal
    /// fingerprint: a function's path may have changed owner by a replacement, which keeps its signature; any
    /// other definition must still be its module's, whose cell or type the module links.
    ///
    /// @throws be.imgn.script.DefinitionsChangedException naming the first path, in `uses`' order, that is no
    ///     longer published, changed owner, or whose fingerprint changed
    public void validatePublicationUses(List<DefinitionFingerprint> uses) {
        for (var use : uses) {
            throwIfChanged(PublicationUses.differenceFrom(use, table, "module"));
        }
    }

    /// Throws the `DefinitionsChangedException` that `difference` describes, if there is one.
    private static void throwIfChanged(DefinitionFingerprint.@Nullable Difference difference) {
        if (difference != null) {
            throw ApiAccess.factory().newDefinitionsChangedException(difference.name(), difference.message());
        }
    }

    /// Defines a global variable, or redefines one, and sets its value to `initialValue`, a value of `type` checked by
    /// the caller.
    ///
    /// @return the entry of the variable
    /// @throws IllegalStateException if the redefinition is not allowed (design 4.1)
    public GlobalEntry defineVariable(String path, Type type, boolean readOnly, @Nullable Object initialValue) {
        var entry = define(path, new VariableSignature(type, readOnly));
        Cells.set(entry.cell(), initialValue);
        return entry;
    }

    /// Defines a global variable of a struct type, or redefines one, and sets its value to `initialValue`, an
    /// instance of the record of `signature` checked by the caller (milestone 4 design 8.3).
    ///
    /// A redefinition with the same signature keeps the definition, its cells and its bridge, and sets the value
    /// through the bridge. Any other definition runs in three phases, so that a failure leaves the old definition,
    /// if any, as it was (plan refinement 14): the checks (the engine's definitions, the dependants of the old
    /// definition, the path); then the new cells, the bridge `bridges` compiles for them and the value written
    /// through it, where an exception of the record's code propagates unchanged; last, the new entry is
    /// installed and the old one retired. The record's code is host code and may itself define the path: once the
    /// value is written, the path must still have the definition it had, and the checks are run again, so that
    /// what the record's code did stays whole and this definition installs nothing (plan amendment 33).
    ///
    /// @return the entry of the variable
    /// @throws IllegalStateException if the definition or the redefinition is not allowed (design 4.1), or the
    ///     record's code changed the definition of the path while the value was written
    public GlobalEntry defineStructVariable(
            String path, VariableSignature signature, Object initialValue, StructBridgeCompiler bridges) {
        var current = checkStructDefinition(path, signature);
        if (current != null && current.record().signature().equals(signature)) {
            requireBridge(current).setter().set(initialValue);
            requireUnchangedBy(current, path);
            return current;
        }
        var cells = new ArrayList<Object>();
        for (var scalar : new Layouts().layoutOf(signature.type()).scalars()) {
            cells.add(Cells.newCell(scalar.type()));
        }
        var bridge = bridges.compile(path, signature, cells);
        bridge.setter().set(initialValue);
        requireUnchangedBy(current, path);
        checkStructDefinition(path, signature);
        if (current != null) {
            retire(current);
        }
        var record = DefinitionRecord.newDefinition(path, signature);
        table.add(record);
        var entry = new GlobalEntry(record, cells, bridge);
        entries.put(path, entry);
        return entry;
    }

    /// Defines a global constant, or redefines one.
    ///
    /// @throws IllegalStateException if the redefinition is not allowed (design 4.1)
    public void defineConstant(String path, Type type, Object value) {
        define(path, new ConstantSignature(type, value));
    }

    /// Defines a host function whose calls go to `target`, the implementation adapted to the script semantics, or
    /// redefines one. A redefinition with the same signature retargets the function's call site, so every unit that
    /// calls it uses `target` from its next call (design 4.1).
    ///
    /// @throws IllegalStateException if the redefinition is not allowed (design 4.1)
    public void defineFunction(String path, FunctionSignature signature, MethodHandle target) {
        define(path, signature).callSite().setTarget(target);
    }

    /// Returns the entry of the global variable `path`.
    ///
    /// @throws IllegalArgumentException if `path` is not defined, or is not a variable
    public GlobalEntry variable(String path) {
        var record = table.lookup(path);
        if (record == null) {
            var reason = table.isNamespace(path) ? "it is a namespace" : "it is not defined";
            throw new IllegalArgumentException("'" + path + "' is not a global variable: " + reason);
        }
        var kind = switch (record.signature()) {
            case VariableSignature _, PublishedSignature(ModuleExport.VariableExport _) -> "";
            case PublishedSignature(ModuleExport.TypeExport _) -> "a type";
            case PublishedSignature _, ConstantSignature _ -> "a constant";
            case FunctionSignature _, ScriptFunctionSignature _ -> "a function";
            case ClassSignature _ -> "a class";
            case StructSignature _ -> "a struct";
            case HostArraySignature _ -> "a host array";
        };
        if (!kind.isEmpty()) {
            throw new IllegalArgumentException("'" + path + "' is not a global variable: it is " + kind);
        }
        return entryOf(path);
    }

    /// Checks that a module compiled against the interfaces of other modules may link against the modules
    /// installed now (milestone 6 design 6.5): each of `modules`, those it imports or links, is installed, and
    /// each of `uses`, the fingerprints of the definitions of other modules it uses as it was compiled against
    /// them, is equal to the installed module's fingerprint of the same definition, the layouts of the types it
    /// reaches included. A module compiled against another installation, or another VM, with the same interface
    /// passes; any change of a signature or a reachable layout is refused before anything is linked.
    ///
    /// @throws be.imgn.script.DefinitionsChangedException naming the first module, in `modules`' order, that is
    ///     not installed, or else the first definition, in `uses`' order, that is no longer exported or
    ///     changed, or the first type it reaches whose layout changed
    public void validateInterfaces(List<String> modules, List<DefinitionFingerprint> uses) {
        for (var module : modules) {
            if (table.moduleInterface(module) == null) {
                throw ApiAccess.factory()
                        .newDefinitionsChangedException(module, "module '" + module + "' is not installed");
            }
        }
        for (var use : uses) {
            var installedModule = table.moduleInterface(use.module());
            var installed = installedModule == null ? null : installedModule.fingerprint(use.key());
            if (installed == null) {
                var message = "'" + use.name() + "' is no longer exported by module '" + use.module() + "'";
                throw ApiAccess.factory().newDefinitionsChangedException(use.name(), message);
            }
            throwIfChanged(use.differenceFrom(installed, "module"));
        }
    }

    /// Checks that each dependency of a unit has a current definition with the signature it was compiled
    /// against (design 7.3). A snippet's dependency on a module's publication is checked by the publication's
    /// fingerprint, as a module's use of one is (milestone 6 design 6.8): the same module installed in another
    /// VM passes, though its types are not the ones the signature names.
    ///
    /// @param unit how messages name the unit: `module` or `snippet`
    /// @throws be.imgn.script.DefinitionsChangedException naming the first dependency, in `dependencies`'
    ///     order, that changed, or the first type a publication it uses reaches whose layout changed
    public void validate(List<Dependency> dependencies, String unit) {
        for (var dependency : dependencies) {
            throwIfChanged(differenceOf(dependency, table, unit));
        }
    }

    /// Returns how `dependency` of a unit (`module` or `snippet`) differs from its definition in `scope`, or
    /// `null` if it is current.
    private static DefinitionFingerprint.@Nullable Difference differenceOf(
            Dependency dependency, GlobalScope scope, String unit) {
        var publication = dependency.publication();
        if (publication != null) {
            return PublicationUses.differenceFrom(publication, scope, unit);
        }
        var current = scope.lookup(dependency.path());
        if (current != null && current.signature().equals(dependency.signature())) {
            return null;
        }
        var was = "'" + dependency.signature().describe() + "'";
        var message = current == null
                ? "global '" + dependency.path() + "' (" + was + " when the " + unit + " was compiled) is not defined"
                : "global '" + dependency.path() + "' changed from " + was + " to '"
                        + current.signature().describe() + "' since the " + unit + " was compiled";
        return new DefinitionFingerprint.Difference(dependency.path(), message);
    }

    /// Returns every difference between the definitions the modules `modules` of a restore were compiled against
    /// and those of this VM, each module checked as its installation would check it once the modules before it
    /// in the list are installed (milestone 7 design 10.1 phase 1, R2-m9): the modules it imports are before it,
    /// the definitions it uses of them and of the VM are current, and its paths are free or still permitted to
    /// it. A module `savedModules` names, one the save lists, may replace a function without this VM's
    /// permission, which the host cannot give for a path a module of the list publishes before the restore: the
    /// saved VM gave it. Changes nothing.
    public List<DefinitionFingerprint.Difference> batchDifferences(
            List<BatchModule> modules, Set<String> savedModules) {
        return differences(modules, table, savedModules::contains);
    }

    /// Returns every difference between the definitions the modules `modules` of a reload were compiled against
    /// and those the VM will have (milestone 7 design HR4), each module checked as [#batchDifferences] does, the
    /// definitions being those of a [ReloadScope] without the modules `replaced`: a replaced module's paths are
    /// its own to publish again, and the functions it replaced its own to replace again. Changes nothing.
    public List<DefinitionFingerprint.Difference> reloadDifferences(List<BatchModule> modules, Set<String> replaced) {
        return differences(modules, new ReloadScope(table, replaced), _ -> false);
    }

    private List<DefinitionFingerprint.Difference> differences(
            List<BatchModule> modules, GlobalScope definitions, Predicate<String> attested) {
        var differences = new ArrayList<DefinitionFingerprint.Difference>();
        var overlay = new BatchOverlay(definitions);
        for (var module : modules) {
            for (var linked : module.linkedModules()) {
                if (overlay.moduleInterface(linked) == null) {
                    differences.add(new DefinitionFingerprint.Difference(
                            linked,
                            "module '" + module.name() + "' imports module '" + linked
                                    + "', which is neither installed nor before it in the list"));
                }
            }
            for (var use : module.interfaceUses()) {
                addIfChanged(differences, interfaceDifference(use, overlay));
            }
            for (var dependency : module.dependencies()) {
                addIfChanged(differences, differenceOf(dependency, overlay, "module"));
            }
            for (var publication : module.publications()) {
                var attestedReplacement = attested.test(module.name());
                addIfChanged(
                        differences, publicationDifference(module.name(), publication, overlay, attestedReplacement));
            }
            for (var use : module.publicationUses()) {
                addIfChanged(differences, PublicationUses.differenceFrom(use, overlay, "module"));
            }
            overlay.add(module.moduleInterface());
        }
        return differences;
    }

    private static DefinitionFingerprint.@Nullable Difference interfaceDifference(
            DefinitionFingerprint use, GlobalScope scope) {
        var installedModule = scope.moduleInterface(use.module());
        var installed = installedModule == null ? null : installedModule.fingerprint(use.key());
        if (installed == null) {
            return new DefinitionFingerprint.Difference(
                    use.name(), "'" + use.name() + "' is no longer exported by module '" + use.module() + "'");
        }
        return use.differenceFrom(installed, "module");
    }

    /// Returns why the module `moduleName` may not make `publication` once the modules `overlay` counts as
    /// installed are: a new path one of them publishes, or one the definitions under the overlay define; a
    /// replacement no longer permitted, unless `attested`, or of a function that is not defined, by the VM or by
    /// a module before it, with the signature it replaced.
    private DefinitionFingerprint.@Nullable Difference publicationDifference(
            String moduleName, Publication publication, BatchOverlay overlay, boolean attested) {
        var path = publication.path();
        var publisher = overlay.publisherOf(path);
        if (publisher != null && publication.replaced() == null) {
            return new DefinitionFingerprint.Difference(
                    path, "'" + path + "' is also published by module '" + publisher + "', before it in the list");
        }
        var problem = globalPublications.problemOf(moduleName, publication, overlay, attested);
        return problem == null ? null : new DefinitionFingerprint.Difference(path, problem);
    }

    private static void addIfChanged(
            List<DefinitionFingerprint.Difference> differences, DefinitionFingerprint.@Nullable Difference difference) {
        if (difference != null) {
            differences.add(difference);
        }
    }

    /// Returns the current definition of each dependency of a unit validated against the current definitions, in
    /// order: what an installed snippet linked against, which it compares by identity to decide whether it is still
    /// valid (design 6.4, plan amendment 18).
    public List<DefinitionRecord> currentRecords(List<Dependency> dependencies) {
        var records = new ArrayList<DefinitionRecord>();
        for (var dependency : dependencies) {
            var record = table.lookup(dependency.path());
            if (record == null) {
                throw new IllegalStateException("global '" + dependency.path() + "' is not defined");
            }
            records.add(record);
        }
        return records;
    }

    /// Returns whether each of `records` is still the current definition of its path: no incompatible redefinition
    /// or reload has retired it (design 6.4).
    public boolean areCurrent(List<DefinitionRecord> records) {
        for (var record : records) {
            var current = table.lookup(record.path());
            if (current == null || !current.identity().equals(record.identity())) {
                return false;
            }
        }
        return true;
    }

    /// Returns the entries of the writable variables the host defined, sorted by path in UTF-16 order
    /// (milestone 7 design 4.4): what a save holds of the host's variables. The entries are collected, then
    /// sorted, so the order of the map they are kept in never shows.
    public List<GlobalEntry> writableHostVariables() {
        var variables = new ArrayList<GlobalEntry>();
        for (var entry : entries.values()) {
            var record = entry.record();
            if (record.module() == null
                    && !entry.retired()
                    && record.signature() instanceof VariableSignature variable
                    && !variable.readOnly()) {
                variables.add(entry);
            }
        }
        variables.sort(Comparator.comparing(entry -> entry.record().path()));
        return variables;
    }

    /// Returns the VM's redefinition switch point (design 6.4): it is valid until the next incompatible redefinition
    /// or reload that retires a publication, which invalidates it and replaces it with a new one.
    public SwitchPoint redefinitionSwitchPoint() {
        return redefinitionSwitchPoint;
    }

    /// Invalidates the redefinition switch point and replaces it with a new one, so that every snippet handle
    /// checks at its next call whether a definition it used was retired (design 6.4): a retiring redefinition
    /// does, and a reload that retires a publication (milestone 7 design 11.5 phase 2, R2-S7).
    public void invalidateRedefinitionSwitchPoint() {
        SwitchPoint.invalidateAll(new SwitchPoint[] {redefinitionSwitchPoint});
        redefinitionSwitchPoint = new SwitchPoint();
    }

    /// Returns the definitions as they are, for the journal of a reload that is about to change them (milestone
    /// 7 design 11.5): the table's maps, copy-on-write, which this state copies before its next change; the
    /// entries; and what of each entry may change, its record, bridge, retirement and dependants.
    public Mark mark() {
        var states = new LinkedHashMap<GlobalEntry, GlobalEntry.State>();
        for (var entry : sortedByPath(entries.values())) {
            states.put(entry, entry.state());
        }
        return new Mark(table.save(), new HashMap<>(entries), states);
    }

    /// Puts back the definitions `mark` recorded, undoing every change a reload made since (milestone 7 design
    /// 11.5), and retires each entry defined since, so that its handles refuse use.
    public void reinstate(Mark mark) {
        var added = new ArrayList<GlobalEntry>();
        for (var entry : sortedByPath(entries.values())) {
            if (!mark.states.containsKey(entry)) {
                added.add(entry);
            }
        }
        table.reinstate(mark.table);
        entries.clear();
        entries.putAll(mark.entries);
        mark.states.forEach(GlobalEntry::reinstate);
        for (var entry : added) {
            entry.retire("a reload");
        }
    }

    private static List<GlobalEntry> sortedByPath(Collection<GlobalEntry> unordered) {
        var sorted = new ArrayList<>(unordered);
        sorted.sort(Comparator.comparing(entry -> entry.record().path()));
        return sorted;
    }

    /// Returns the VM's entry of the definition at `path`, or `null` if the VM has none: the path is not
    /// defined, or the engine defines it.
    public @Nullable GlobalEntry entry(String path) {
        return entries.get(path);
    }

    /// Returns the entries of the definitions modules own, in definition order; for the checks of tests.
    public List<GlobalEntry> moduleEntries() {
        var owned = new ArrayList<GlobalEntry>();
        for (var record : table.definitions()) {
            var entry = entries.get(record.path());
            if (entry != null && record.module() != null) {
                owned.add(entry);
            }
        }
        return owned;
    }

    /// Returns a new entry of `publication`, a new path the module whose interface is `moduleInterface`
    /// publishes, with the target or cell `links` gives, without defining it: a reload links the units of its
    /// batch to it, then defines it once that module's initialisers ran (milestone 7 design 11.2, 11.5).
    public GlobalEntry newPublicationEntry(
            ModuleInterface moduleInterface, Publication publication, PublicationLinks links) {
        return GlobalPublications.newEntry(moduleInterface, publication, links);
    }

    /// Defines the path of `entry`, an entry [#newPublicationEntry] made, which must be free, at the end of the
    /// definition order (milestone 7 design 11.5 phase 3).
    public void definePublication(GlobalEntry entry) {
        globalPublications.define(entry);
    }

    /// Retires the publication at `path`, which a reload changes or removes (milestone 7 design 11.2, 11.5
    /// phase 2): its handles refuse every use from now on, and it leaves the definitions. The caller invalidates
    /// the switch point.
    public void retirePublication(String path) {
        var entry = entryOf(path);
        entry.retire("a reload");
        table.remove(path);
        entries.remove(path);
    }

    /// Gives the definition at `path` the signature `signature`, of the same fingerprint, which a reload's new
    /// version of its publisher states with its own types, keeping its identity, owner and place (milestone 7
    /// design 11.2).
    public void refreshPublication(String path, Signature signature) {
        var entry = entryOf(path);
        var refreshed = entry.record().withSignature(signature);
        entry.replaceRecord(refreshed, entry.publisherIndex().value());
        table.replace(refreshed);
    }

    /// Makes the module `moduleName`, of a reload's batch and of index `moduleIndex`, the owner of the function at
    /// `path`, which it replaces
    /// with the host's permission, its call site then calling `target`, as an installation does once its
    /// initialiser returned (milestone 6 design 7.3).
    public void replaceFunction(String path, String moduleName, int moduleIndex, MethodHandle target) {
        globalPublications.replace(path, moduleName, moduleIndex, target);
    }

    /// Returns the cell of the variable a unit's linkage entry names; the unit was validated against the current
    /// definitions.
    public Object cellOf(String path, VariableSignature signature) {
        var entry = entries.get(path);
        if (entry == null || !entry.record().signature().equals(signature)) {
            throw new IllegalStateException("global variable '" + path + "' does not match the validated unit");
        }
        return entry.cell();
    }

    /// Returns the cell of scalar `scalar` of the variable of a struct type a unit's linkage entry names (milestone
    /// 4 design 7.6); the unit was validated against the current definitions.
    public Object scalarCellOf(String path, VariableSignature signature, int scalar) {
        var entry = entries.get(path);
        if (entry == null || !entry.record().signature().equals(signature)) {
            throw new IllegalStateException("global variable '" + path + "' does not match the validated unit");
        }
        return entry.scalarCells().get(scalar);
    }

    /// Returns the call site of the host function or published function a unit's linkage entry names: the VM's own
    /// for a function of the VM or of a module (milestone 6 design 7.2), the engine's shared one for a function of
    /// the engine. The unit was validated against the current definitions, and was compiled by this VM's engine.
    public CallSite callSiteOf(String path, CallableSignature signature) {
        var record = table.lookup(path);
        // A module may be compiled against another VM's publication, whose types are other objects with the same
        // fingerprint, which its installation checked; a snippet depends on the publication's signature itself.
        var matches = record != null
                && (signature instanceof ScriptFunctionSignature
                        ? record.signature() instanceof ScriptFunctionSignature
                        : record.signature().equals(signature));
        if (record == null || !matches) {
            throw new IllegalStateException("global function '" + path + "' does not match the validated unit");
        }
        return record.engineLevel()
                ? engineDefinitions.callSite(path)
                : entryOf(path).callSite();
    }

    /// Registers `moduleName` as a dependant of the current definition of each dependency (design 2.5), so that an
    /// incompatible redefinition of one of them is rejected.
    public void addDependant(String moduleName, List<Dependency> dependencies) {
        for (var dependency : dependencies) {
            entryOf(dependency.path()).addDependant(moduleName);
        }
    }

    /// Undoes [#addDependant(String, List)] for a module whose installation failed, including a registration that
    /// stopped partway.
    public void removeDependant(String moduleName, List<Dependency> dependencies) {
        for (var dependency : dependencies) {
            var entry = entries.get(dependency.path());
            if (entry != null) {
                entry.removeDependant(moduleName);
            }
        }
    }

    private GlobalEntry define(String path, Signature signature) {
        var current = checkDefinition(path, signature);
        if (current != null) {
            if (current.record().signature().equals(signature)) {
                return current;
            }
            retire(current);
        }
        var record = DefinitionRecord.newDefinition(path, signature);
        table.add(record);
        var cell = signature instanceof VariableSignature variable ? Cells.newCell(variable.type()) : null;
        var callSite =
                signature instanceof FunctionSignature function ? new MutableCallSite(function.methodType()) : null;
        var entry = new GlobalEntry(record, cell, callSite, ModuleIndex.NONE);
        entries.put(path, entry);
        return entry;
    }

    /// Checks that the VM may define `path` with `signature`: the engine does not define it, and a definition of
    /// the VM with another signature has no dependants. Returns the VM's current entry of the path, if any.
    private @Nullable GlobalEntry checkDefinition(String path, Signature signature) {
        var existing = table.lookup(path);
        if (existing != null && existing.engineLevel()) {
            throw new IllegalStateException("cannot define '" + path + "': the engine defines it, and a VM cannot "
                    + "redefine the engine's definitions");
        }
        var moduleConflict = globalPublications.hostConflict(path);
        if (moduleConflict != null) {
            throw new IllegalStateException("cannot define '" + path + "': " + moduleConflict);
        }
        var current = entries.get(path);
        if (current != null && !current.record().signature().equals(signature)) {
            requireNoDependants(current, signature);
        }
        return current;
    }

    /// Checks that the VM may define `path` with the struct signature `signature`, as [#checkDefinition] does, and,
    /// for a new definition, that the path is free. Returns the VM's current entry of the path, if any.
    private @Nullable GlobalEntry checkStructDefinition(String path, VariableSignature signature) {
        var current = checkDefinition(path, signature);
        if (current == null) {
            table.requireDefinable(path);
        }
        return current;
    }

    /// Checks that the definition of `path` is still `before`, the entry it had (`null` for none) before a record's
    /// code ran: that code may define or redefine the path itself, and then the definition that wrote its value is
    /// no longer the one to install or keep.
    ///
    /// @throws IllegalStateException if the record's code changed the definition of `path`
    private void requireUnchangedBy(@Nullable GlobalEntry before, String path) {
        var now = entries.get(path);
        if (now != before || (before != null && before.retired())) {
            throw new IllegalStateException("cannot define '" + path + "': the code of its record changed its "
                    + "definition while the initial value was being written");
        }
    }

    private static StructBridge requireBridge(GlobalEntry entry) {
        var bridge = entry.structBridge();
        if (bridge == null) {
            throw new IllegalStateException("global variable '" + entry.record().path() + "' has no struct bridge");
        }
        return bridge;
    }

    private static void requireNoDependants(GlobalEntry current, Signature signature) {
        var dependants = current.dependants();
        if (!dependants.isEmpty()) {
            var modules = dependants.size() == 1
                    ? "module '" + dependants.getFirst() + "' depends"
                    : "modules '" + String.join("', '", dependants) + "' depend";
            throw new IllegalStateException("cannot redefine '"
                    + current.record().path() + "' from '"
                    + current.record().signature().describe() + "' to '" + signature.describe() + "': " + modules
                    + " on it");
        }
    }

    /// Retires a definition that an incompatible redefinition replaces: its handles fail from now on, it leaves the
    /// definition order, and the redefinition switch point is invalidated, so that every snippet handle checks at
    /// its next call whether it used the definition (design 6.4).
    private void retire(GlobalEntry entry) {
        entry.retire("an incompatible redefinition");
        var path = entry.record().path();
        table.remove(path);
        entries.remove(path);
        invalidateRedefinitionSwitchPoint();
    }

    private GlobalEntry entryOf(String path) {
        var entry = entries.get(path);
        if (entry == null) {
            throw new IllegalStateException("global '" + path + "' is not defined by the VM");
        }
        return entry;
    }

    /// The definitions of a VM as [#mark()] recorded them, which [#reinstate(Mark)] puts back.
    public static final class Mark {

        private final DefinitionTable.Saved table;

        /// The entries, by path; looked up only.
        private final Map<String, GlobalEntry> entries;

        /// What of each entry may change, in path order; entries have identity equality.
        private final Map<GlobalEntry, GlobalEntry.State> states;

        private Mark(
                DefinitionTable.Saved table,
                Map<String, GlobalEntry> entries,
                Map<GlobalEntry, GlobalEntry.State> states) {
            this.table = table;
            this.entries = entries;
            this.states = states;
        }
    }
}
