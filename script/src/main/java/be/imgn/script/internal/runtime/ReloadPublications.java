package be.imgn.script.internal.runtime;

import be.imgn.script.internal.compiler.CompilationResult;
import be.imgn.script.internal.runtime.VmRuntime.RestoredModule;
import be.imgn.script.internal.runtime.support.FunctionValue;
import be.imgn.script.internal.save.SavedFunction;
import be.imgn.script.internal.semantics.FunctionType;
import be.imgn.script.internal.vm.DefinitionFingerprint;
import be.imgn.script.internal.vm.DefinitionRecord;
import be.imgn.script.internal.vm.GlobalEntry;
import be.imgn.script.internal.vm.ModuleInterface;
import be.imgn.script.internal.vm.ModuleStateSchema;
import be.imgn.script.internal.vm.Publication;
import be.imgn.script.internal.vm.Signature;
import be.imgn.script.internal.vm.Signature.FunctionSignature;
import be.imgn.script.internal.vm.Signature.ScriptFunctionSignature;
import java.lang.invoke.MethodHandle;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// What a reload does to the global definitions its batch publishes and replaces (milestone 7 design 11.2,
/// 11.3), decided in phase 1, before anything changes:
///
/// - a path a replaced module published, whose new version publishes it again with an equal fingerprint and the
///   same layout (a function's method type, a variable's cells), is **kept**: its record, with the new
///   version's signature, its cell and its call site, retargeted in the switch when the module owns the path;
///   snippets linked against it stay valid;
/// - any other path a replaced module published is **retired** in the switch, which invalidates the
///   redefinition switch point (R2-S7): its handles refuse use, snippets relink, and an installed module
///   outside the batch that uses it, or a module that replaced its function, refuses the reload;
/// - a function a replaced module replaced must be replaced again by its new version with the same signature,
///   or the reload is refused: its definer's implementation is gone; where the module owns the path, its call
///   site is retargeted in the switch;
/// - every other new path of the batch, a replaced module's new or changed one or an addition's, gets a new
///   entry once its module's unit is defined, which the units of the batch link to, and which is defined once
///   the module's initialisers ran (phase 3), as an installation defines its paths; so is every function a
///   module of the batch replaces for the first time, with the host's permission.
///
/// While the reload runs, it is the VM's view of the definitions as they will be, for the linkage of the batch
/// and the round trip's values of paths. Used on the VM's thread, for one reload.
final class ReloadPublications {

    private final VmRuntime runtime;
    private final List<CompilationResult> batch;
    private final Map<String, InstalledModule> replaced;

    /// The module whose trap each path retired names, by path, in the order they were decided.
    private final Map<String, String> retiring = new LinkedHashMap<>();

    /// The signature each kept path a replaced module published takes, by path, in the order they were decided.
    private final Map<String, Signature> refreshed = new LinkedHashMap<>();

    /// The kept paths whose owner is a module of the batch, with that module's new publication, by path, in the
    /// order they were decided.
    private final Map<String, OwnedPath> retargeted = new LinkedHashMap<>();

    /// The new paths of each module of the batch, by module name. Looked up only.
    private final Map<String, List<Publication>> newPaths = new HashMap<>();

    /// The functions each module of the batch replaces for the first time, by module name. Looked up only.
    private final Map<String, List<Publication>> newReplacements = new HashMap<>();

    /// The signature of each new path, by path. Looked up only.
    private final Map<String, Signature> newSignatures = new HashMap<>();

    /// The module that publishes each new path, by path. Looked up only.
    private final Map<String, String> newPublishers = new HashMap<>();

    /// The entry of each new path, made once its module's unit is defined, by path. Looked up only.
    private final Map<String, GlobalEntry> entries = new HashMap<>();

    /// The target of the call site of each kept function whose owner is a module of the batch, by path, in the
    /// order they were decided.
    private final Map<String, MethodHandle> keptTargets = new LinkedHashMap<>();

    /// The target of each function a module of the batch replaces for the first time, by module name, then by
    /// path. Looked up only.
    private final Map<String, Map<String, MethodHandle>> replacementTargets = new HashMap<>();

    /// The values of the paths the reload retires or adds, which the round trip and the batch's linkage make.
    private @Nullable RestoreSlots slots;

    ReloadPublications(VmRuntime runtime, List<CompilationResult> batch, Map<String, InstalledModule> replaced) {
        this.runtime = runtime;
        this.batch = List.copyOf(batch);
        this.replaced = Map.copyOf(replaced);
    }

    /// Decides what the reload does to each publication of the batch, old and new, and adds to `differences`
    /// every reason to refuse it: a replacement a replaced module no longer makes, a retired path another module
    /// replaced, and an installed module outside the batch that uses a retired path.
    void plan(List<DefinitionFingerprint.Difference> differences) {
        for (var module : batch) {
            var old = replaced.get(module.moduleName());
            // Looked up only: the module's new publications, by path.
            var current = new HashMap<String, Publication>();
            module.publications().forEach(publication -> current.put(publication.path(), publication));
            // Looked up only: the paths of the old version decided, which the new version does not add.
            var decided = new HashSet<String>();
            if (old != null) {
                for (var publication : old.compiled().publications()) {
                    var next = current.get(publication.path());
                    if (publication.replaced() == null) {
                        planOwnPath(old, module, publication, next, differences);
                    } else {
                        planReplacement(old, publication, next, differences);
                    }
                    decided.add(publication.path());
                }
            }
            planAdded(module, decided);
        }
        for (var path : retiring.keySet()) {
            requireNoUserOutside(path, changeOf(path), differences);
        }
    }

    /// Returns how a message says what the reload does to the path `path`, which it retires.
    private String changeOf(String path) {
        var publisher = newPublishers.get(path);
        if (publisher == null) {
            return "which the reload removes";
        }
        if (publisher.equals(retiring.get(path))) {
            return "whose layout changed in the reload";
        }
        return "which the reload moves to module '" + publisher + "'";
    }

    /// Decides the fate of `publication`, a path the replaced module `old` published, which its new version
    /// `module` publishes as `next`, or not.
    private void planOwnPath(
            InstalledModule old,
            CompilationResult module,
            Publication publication,
            @Nullable Publication next,
            List<DefinitionFingerprint.Difference> differences) {
        var path = publication.path();
        var record = Objects.requireNonNull(runtime.globals().entry(path), "a published path")
                .record();
        if (next != null && next.replaced() == null && sameLayout(old, module, publication, next)) {
            refreshed.put(path, interfaceOf(module).publishedSignature(path));
            if (next.descriptor() != null && old.name().equals(record.module())) {
                retargeted.put(path, new OwnedPath(module.moduleName(), next));
            }
            return;
        }
        retiring.put(path, Objects.requireNonNullElse(record.module(), old.name()));
        var change = next == null ? "removes" : "changes";
        for (@Nullable DefinitionRecord replacer = record;
                replacer != null && replacer.previous() != null;
                replacer = replacer.previous()) {
            differences.add(new DefinitionFingerprint.Difference(
                    path,
                    "module '" + replacer.module() + "' replaces '" + path + "', which the reload " + change
                            + "; a reload cannot change or remove a function a module replaced"));
        }
    }

    /// Returns whether `next`, the publication of `module` at the path `old` published as `publication`, keeps
    /// what other code links to: an equal fingerprint, and for a function the same method type, for a variable
    /// the same layout, whose cells the reload keeps.
    private static boolean sameLayout(
            InstalledModule old, CompilationResult module, Publication publication, Publication next) {
        var path = publication.path();
        var before = Objects.requireNonNull(interfaceOf(old.compiled()).publication(path), path);
        var after = interfaceOf(module).publication(path);
        if (after == null
                || before.differenceFrom(after, "module") != null
                || !Objects.equals(publication.descriptor(), next.descriptor())) {
            return false;
        }
        var oldVariable = variableNamed(old.schema(), path);
        var variable = variableNamed(schemaOf(module), path);
        if (oldVariable == null || variable == null) {
            return oldVariable == null && variable == null;
        }
        return oldVariable.layoutFingerprint() == variable.layoutFingerprint()
                && oldVariable.cellNames().equals(variable.cellNames());
    }

    /// Checks that `next`, the new version's publication at the path whose function the replaced module `old`
    /// replaced as `publication`, replaces it again; records the path as kept, to be retargeted if the module
    /// owns it.
    private void planReplacement(
            InstalledModule old,
            Publication publication,
            @Nullable Publication next,
            List<DefinitionFingerprint.Difference> differences) {
        var path = publication.path();
        var signature = Objects.requireNonNull(publication.replaced(), "a replaced signature");
        // A replacement of another signature is no replacement: compiling or checking the batch refuses it.
        if (next == null || next.replaced() == null) {
            differences.add(new DefinitionFingerprint.Difference(
                    path,
                    "module '" + old.name() + "' replaces '" + path + "' ('" + signature.describe()
                            + "'), and its new version does not replace it; a reload keeps every replacement,"
                            + " since the replaced function's definer no longer provides it"));
            return;
        }
        var record = Objects.requireNonNull(runtime.globals().entry(path), "a replaced path")
                .record();
        if (old.name().equals(record.module())) {
            retargeted.put(path, new OwnedPath(old.name(), next));
        }
    }

    /// Records the publications of `module` that the paths `decided` of its old version do not cover: its new
    /// paths, and the functions it replaces for the first time.
    private void planAdded(CompilationResult module, Set<String> decided) {
        var moduleName = module.moduleName();
        var paths = new ArrayList<Publication>();
        var replacements = new ArrayList<Publication>();
        for (var publication : module.publications()) {
            var path = publication.path();
            if (publication.replaced() != null) {
                if (!decided.contains(path)) {
                    replacements.add(publication);
                }
            } else if (!refreshed.containsKey(path)) {
                paths.add(publication);
                newSignatures.put(path, interfaceOf(module).publishedSignature(path));
                newPublishers.put(path, moduleName);
            }
        }
        newPaths.put(moduleName, paths);
        newReplacements.put(moduleName, replacements);
    }

    /// Adds to `differences` each installed module outside the batch that uses the path `path`, which the reload
    /// retires, as `change` says: a dependant of its definition, or a module compiled against its fingerprint
    /// (HR3).
    private void requireNoUserOutside(String path, String change, List<DefinitionFingerprint.Difference> differences) {
        var entry = Objects.requireNonNull(runtime.globals().entry(path), "a retired path");
        var dependants = entry.dependants();
        for (var module : runtime.modules()) {
            if (isInBatch(module.name())) {
                continue;
            }
            var uses = dependants.contains(module.name());
            for (var use : module.compiled().publicationUses()) {
                uses |= use.key().equals(path);
            }
            if (uses) {
                differences.add(new DefinitionFingerprint.Difference(
                        path,
                        "module '" + module.name() + "' uses '" + path + "', " + change + "; reload '" + module.name()
                                + "' with it"));
            }
        }
    }

    private boolean isInBatch(String moduleName) {
        for (var module : batch) {
            if (module.moduleName().equals(moduleName)) {
                return true;
            }
        }
        return false;
    }

    // The view of the definitions as they will be, while the reload runs.

    /// Makes `reloadSlots` the provider of the values of the paths the reload retires or adds.
    void useSlots(RestoreSlots reloadSlots) {
        this.slots = reloadSlots;
    }

    /// Returns whether the reload retires or adds the path `path`, whose value, if any, is then a new one.
    boolean changes(String path) {
        return retiring.containsKey(path) || newSignatures.containsKey(path);
    }

    /// Returns the signature the definition at `path` will have once the reload is done, or `null` if there will
    /// be none.
    @Nullable
    Signature signatureAfter(String path) {
        var added = newSignatures.get(path);
        if (added != null) {
            return added;
        }
        if (retiring.containsKey(path)) {
            return null;
        }
        var kept = refreshed.get(path);
        if (kept != null) {
            return kept;
        }
        var record = runtime.globals().scope().lookup(path);
        return record == null ? null : record.signature();
    }

    /// Returns the new entry of the new path `path`, if its module's unit is defined, else `null`.
    @Nullable
    GlobalEntry newEntry(String path) {
        return entries.get(path);
    }

    /// Returns the value of the path `path`, which the reload retires or adds, that the round trip and the
    /// batch's units share: a new one, not linked.
    FunctionValue newPathValue(String path) {
        return Objects.requireNonNull(slots, "the slots of the reload").pathValue(path);
    }

    /// Makes the entries of the new paths of `unit`, a module of the batch whose unit is now defined, and the
    /// targets of the functions it owns or replaces, before the next module's unit links them.
    void defined(RestoredModule unit) {
        var moduleName = unit.module().name();
        var links = new InstalledPublications(unit.module());
        var moduleInterface = interfaceOf(unit.compiled());
        for (var publication : newPaths.getOrDefault(moduleName, List.of())) {
            entries.put(publication.path(), runtime.globals().newPublicationEntry(moduleInterface, publication, links));
        }
        for (var entry : retargeted.entrySet()) {
            if (entry.getValue().module().equals(moduleName)) {
                keptTargets.put(entry.getKey(), targetOf(entry.getValue().publication(), links));
            }
        }
        var targets = new LinkedHashMap<String, MethodHandle>();
        for (var publication : newReplacements.getOrDefault(moduleName, List.of())) {
            targets.put(publication.path(), targetOf(publication, links));
        }
        replacementTargets.put(moduleName, targets);
    }

    /// Returns the target of the call site of the path `publication` names, which a module of the batch publishes
    /// or replaces, of the module `links` links: its host bridge for a host function's path.
    private static MethodHandle targetOf(Publication publication, InstalledPublications links) {
        return links.functionTarget(publication, publication.replaced() instanceof FunctionSignature);
    }

    // Phase 2.

    /// Retires the paths the reload retires, invalidating the switch point once if it retires any, with the old
    /// values of their paths, and gives each kept path its new signature and, if a module of the batch owns it,
    /// its new target.
    void switchOver(ReloadSwitch reloadSwitch) {
        for (var entry : retiring.entrySet()) {
            var path = entry.getKey();
            var oldValue = runtime.existingPathValue(path);
            var record = Objects.requireNonNull(runtime.globals().entry(path), "a retired path")
                    .record();
            if (oldValue != null) {
                reloadSwitch.retirePathValue(path, oldValue, entry.getValue(), descriptionOf(record));
            }
            reloadSwitch.retirePublication(path, entry.getValue());
        }
        if (!retiring.isEmpty()) {
            reloadSwitch.invalidateSwitchPoint();
        }
        refreshed.forEach(reloadSwitch::refreshPublication);
        keptTargets.forEach(reloadSwitch::retargetPublication);
    }

    /// Returns the description of the old value of the path `record` defined, of its function type, which a
    /// later save writes for a Java-held value of it, or `null` if it is not a script function.
    private static @Nullable List<SavedFunction> descriptionOf(DefinitionRecord record) {
        if (!(record.signature() instanceof ScriptFunctionSignature function)) {
            return null;
        }
        var type = new FunctionType(function.parameterTypes(), function.returnType());
        return List.of(new SavedFunction(FunctionIdentity.globalPath(record.path()), type, List.of(), 0));
    }

    // Phase 3.

    /// Defines the new paths of the module `moduleName` of the batch and makes its first replacements, once its
    /// initialisers ran.
    void publish(String moduleName, ReloadSwitch reloadSwitch) {
        for (var publication : newPaths.getOrDefault(moduleName, List.of())) {
            reloadSwitch.definePublication(
                    Objects.requireNonNull(entries.get(publication.path()), "the entry of a new path"));
        }
        replacementTargets
                .getOrDefault(moduleName, Map.of())
                .forEach((path, target) -> reloadSwitch.replaceFunction(path, moduleName, target));
    }

    // Lookups.

    private static ModuleInterface interfaceOf(CompilationResult module) {
        return Objects.requireNonNull(module.moduleInterface(), "moduleInterface");
    }

    private static ModuleStateSchema schemaOf(CompilationResult module) {
        return Objects.requireNonNull(module.stateSchema(), "stateSchema");
    }

    private static ModuleStateSchema.@Nullable Variable variableNamed(ModuleStateSchema schema, String name) {
        for (var variable : schema.variables()) {
            if (variable.name().equals(name)) {
                return variable;
            }
        }
        return null;
    }

    /// A kept path whose owner is a module of the batch.
    ///
    /// @param module the module
    /// @param publication its new version's publication at the path
    private record OwnedPath(String module, Publication publication) {}
}
