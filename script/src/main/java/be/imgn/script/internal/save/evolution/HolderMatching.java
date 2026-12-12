package be.imgn.script.internal.save.evolution;

import be.imgn.script.Mismatch;
import be.imgn.script.internal.save.SaveWork;
import be.imgn.script.internal.save.SavedModule;
import be.imgn.script.internal.save.SavedTypeNames;
import be.imgn.script.internal.save.SlotProvider;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// Matches the roots of a save to current holders (milestone 7 design 9.2, 9.3): each module variable of a kept
/// module to the current variable of its name, and each saved host variable to the VM's writable host variable of
/// its path, of a script-value type for one whose value is saved (R2-S9), asking a [Mismatch.VariableMissing] or
/// a [Mismatch.HostVariableMissing] for each that has none.
final class HolderMatching {

    private static final Set<Answer.Kind> DROP_OR_RENAME = Set.of(Answer.Kind.DROP, Answer.Kind.RENAME);

    private final SaveSkeleton skeleton;
    private final CurrentCode code;
    private final Decisions decisions;
    private final MigrationLog log;
    private final int[] rootSavedTypes;

    /// Per saved host variable: the current path of a binding one, whose value is not saved; `null` for one
    /// whose value is saved, or that was dropped.
    private final @Nullable String[] bindingPaths;

    /// The saved variables' names by module, and the saved host variables' paths, made when a rename is first
    /// checked against them. Looked up only.
    private @Nullable Map<String, Set<String>> savedVariables;

    private @Nullable Set<String> savedPaths;

    /// The name of each saved type, as messages give it, once built: a mismatch per variable names its type.
    private final @Nullable String[] savedTypeNames;

    HolderMatching(
            SaveSkeleton skeleton, CurrentCode code, Decisions decisions, MigrationLog log, int[] rootSavedTypes) {
        this.skeleton = skeleton;
        this.code = code;
        this.decisions = decisions;
        this.log = log;
        this.rootSavedTypes = rootSavedTypes;
        this.bindingPaths = new String[skeleton.hostVariables().size()];
        this.savedTypeNames = new String[skeleton.schema().types().size()];
        Arrays.fill(rootSavedTypes, -1);
    }

    /// Matches the variables of the kept modules, in saved order.
    void matchModuleVariables() {
        // Looked up only: the current variables a saved one became, as module and name.
        var taken = new HashSet<String>();
        for (var root = 0; root < skeleton.roots().size(); root++) {
            var savedRoot = skeleton.roots().get(root);
            if (savedRoot.kind() != SaveSkeleton.Root.MODULE_VARIABLE) {
                continue;
            }
            // A host variable's owner is no module.
            var currentModule = decisions.moduleNames()[savedRoot.owner()];
            if (currentModule == null) {
                continue;
            }
            var module = skeleton.modules().get(savedRoot.owner());
            var variable = module.variables().get(savedRoot.position());
            var name = code.variable(currentModule, variable.name()) != null
                    ? variable.name()
                    : askVariable(module.name(), currentModule, variable, taken);
            if (name != null) {
                taken.add(currentModule + "." + name);
                decisions.rootNames()[root] = name;
                decisions.rootTypes()[root] = Objects.requireNonNull(code.variable(currentModule, name))
                        .type();
                rootSavedTypes[root] = variable.type();
            }
        }
    }

    private @Nullable String askVariable(
            String savedModule, String currentModule, SavedModule.Variable variable, Set<String> taken) {
        var typeName = savedTypeName(variable.type());
        var mismatch = new Mismatch.VariableMissing(savedModule, variable.name(), typeName);
        var answer = log.ask(mismatch, DROP_OR_RENAME);
        if (answer.kind() != Answer.Kind.RENAME) {
            return null;
        }
        var renamed = Objects.requireNonNull(answer.name());
        if (code.variable(currentModule, renamed) == null) {
            log.refuse(mismatch, answer, "names no variable of the current module");
            return null;
        }
        if (savedVariableNamed(savedModule, renamed) || taken.contains(currentModule + "." + renamed)) {
            log.refuse(mismatch, answer, "names a variable the save also has, or one another is renamed to");
            return null;
        }
        return renamed;
    }

    private boolean savedVariableNamed(String module, String name) {
        var known = savedVariables;
        if (known == null) {
            known = new HashMap<>();
            for (var saved : skeleton.modules()) {
                var names = known.computeIfAbsent(saved.name(), _ -> new HashSet<>());
                saved.variables().forEach(variable -> names.add(variable.name()));
                SaveWork.charge(saved.variables().size() + 1L);
            }
            savedVariables = known;
        }
        return known.getOrDefault(module, Set.of()).contains(name);
    }

    /// Matches the saved host variables, in saved order.
    void matchHostVariables() {
        var provider = code.provider();
        // Looked up only: the current paths a saved host variable became.
        var taken = new HashSet<String>();
        var roots = hostVariableRoots();
        for (var index = 0; index < skeleton.hostVariables().size(); index++) {
            var saved = skeleton.hostVariables().get(index);
            var reason = reasonOf(provider.hostVariable(saved.path()), saved.saved());
            var path = reason == null ? saved.path() : askHostVariable(index, reason, taken);
            if (path == null) {
                continue;
            }
            taken.add(path);
            if (!saved.saved()) {
                bindingPaths[index] = path;
            }
            var root = roots[index];
            if (root >= 0) {
                decisions.rootNames()[root] = path;
                decisions.rootTypes()[root] = provider.hostVariable(path).type();
                rootSavedTypes[root] = saved.type();
            }
        }
    }

    private String savedTypeName(int type) {
        var known = savedTypeNames[type];
        if (known == null) {
            known = SavedTypeNames.nameOf(skeleton.schema().types(), type);
            savedTypeNames[type] = known;
        }
        return known;
    }

    private @Nullable String askHostVariable(int index, String reason, Set<String> taken) {
        var saved = skeleton.hostVariables().get(index);
        var typeName = savedTypeName(saved.type());
        var mismatch = new Mismatch.HostVariableMissing(saved.path(), typeName, reason);
        var answer = log.ask(mismatch, DROP_OR_RENAME);
        if (answer.kind() != Answer.Kind.RENAME) {
            return null;
        }
        var renamed = Objects.requireNonNull(answer.name());
        var renamedReason = reasonOf(code.provider().hostVariable(renamed), saved.saved());
        if (renamedReason != null) {
            log.refuse(mismatch, answer, "names a host variable that " + renamedReason);
            return null;
        }
        if (savedPaths().contains(renamed) || taken.contains(renamed)) {
            log.refuse(mismatch, answer, "names a host variable the save also has, or one another is renamed to");
            return null;
        }
        return renamed;
    }

    private Set<String> savedPaths() {
        var known = savedPaths;
        if (known == null) {
            known = new HashSet<>();
            for (var variable : skeleton.hostVariables()) {
                known.add(variable.path());
            }
            SaveWork.charge(known.size() + 1L);
            savedPaths = known;
        }
        return known;
    }

    /// Returns the current path of the saved host variable `hostVariable` if it is a kept binding, else `null`.
    @Nullable
    String bindingPath(int hostVariable) {
        return bindingPaths[hostVariable];
    }

    /// Returns why `current` cannot take a saved host variable whose value is saved if `valued`, or `null`.
    private static @Nullable String reasonOf(SlotProvider.HostVariable current, boolean valued) {
        return switch (current.status()) {
            case MISSING -> "is not defined";
            case READ_ONLY -> "is now read-only";
            case CONSTANT -> "is now a constant";
            case JAVA_TYPED -> valued ? "is now of a Java type" : null;
            case WRITABLE -> null;
        };
    }

    /// Returns the root of each saved host variable whose value is saved, by index; -1 for the others.
    private int[] hostVariableRoots() {
        var roots = new int[skeleton.hostVariables().size()];
        Arrays.fill(roots, -1);
        for (var root = skeleton.roots().size() - 1; root >= 0; root--) {
            var savedRoot = skeleton.roots().get(root);
            if (savedRoot.kind() == SaveSkeleton.Root.HOST_VARIABLE) {
                roots[savedRoot.owner()] = root;
            }
        }
        SaveWork.charge(skeleton.roots().size() + 1L);
        return roots;
    }
}
