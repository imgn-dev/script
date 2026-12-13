package be.imgn.script.internal.runtime;

import be.imgn.script.ScriptTrap;
import be.imgn.script.TrapKind;
import be.imgn.script.internal.save.BoundedText;
import be.imgn.script.internal.save.evolution.DetachedState;
import be.imgn.script.internal.vm.ModuleStateSchema;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/// What a restore and a reload do about a use of a variable whose initialiser has not run (milestone 7 design
/// 5.13.9, plan amendments 135 and 144). Phase 3 runs the initialisers of the variables new to the state with the
/// restored state live: a function value or a subscription that state holds may run code using a new variable,
/// which the checker's analysis of the initialisers' calls (E0239) cannot see. Such a use fails the restore or the
/// reload with an `IllegalStateException` naming the variable and the initialiser running: [PendingVariables]
/// refuses it where it happens, and this class throws that failure once the initialiser ended, however it ended.
/// Behind it, as a second line, a `NullPointerException` raised in script code during phase 3 fails it too, and
/// so does a null that phase 3 left in the state where its type allows none, which [#check(VmRuntime)] finds once
/// the initialisers ran.
final class UninitialisedReads {

    /// What the failures of the second line say happened.
    static final String READ_BEFORE_INITIALISER = "an initialiser read a variable before its initialiser ran";

    /// The class names of the runtime's own code, whose `NullPointerException` a null a script passed raises.
    private static final String RUNTIME_PACKAGE = "be.imgn.script.internal.runtime.support.";

    /// The most causes followed: a raise or a host call wraps the exception in a few traps, never more.
    private static final int MAXIMUM_CAUSES = 16;

    private UninitialisedReads() {}

    /// Returns, for each kept saved module of `state`, by name, its variables without a value from the save or the
    /// round trip, in declaration order: new ones, and those a resolution reset. A module new to the state has no
    /// entry: its whole initialiser runs. `schemas` gives the schema of a module by its name, and `operation`,
    /// `restore` or `reload`, names what fails.
    ///
    /// @throws IllegalStateException if such a variable has no initialiser that completes
    static Map<String, List<ModuleStateSchema.Variable>> initialisersOf(
            DetachedState state, Function<String, ModuleStateSchema> schemas, String operation) {
        // Looked up only, never iterated.
        var initialisers = new HashMap<String, List<ModuleStateSchema.Variable>>();
        for (var kept : state.modules()) {
            var restoredNames = new HashSet<String>();
            kept.variables().forEach(variable -> restoredNames.add(variable.name()));
            var pending = new ArrayList<ModuleStateSchema.Variable>();
            for (var variable : schemas.apply(kept.name()).variables()) {
                if (restoredNames.contains(variable.name())) {
                    continue;
                }
                if (!variable.hasInitializer()) {
                    throw new IllegalStateException("module '" + kept.name() + "': the variable '" + variable.name()
                            + "' has no initialiser that completes, so a " + operation + " cannot initialise it");
                }
                pending.add(variable);
            }
            initialisers.put(kept.name(), pending);
        }
        return initialisers;
    }

    /// Runs phase 3's initialisers of `module`: those of `variables`, in order, or its whole initialiser if
    /// `variables` is `null`; `pending` holds the variables whose initialisers have not run, and learns as each
    /// runs.
    ///
    /// @throws IllegalStateException if one of them used a variable before its initialiser ran
    static void initialise(
            InstalledModule module,
            @Nullable List<ModuleStateSchema.Variable> variables,
            HostEntryState entryState,
            PendingVariables pending) {
        var name = module.name();
        if (variables == null) {
            var what = "module '" + name + "'";
            pending.running(what, module, true);
            run(
                    pending,
                    what,
                    name,
                    module.schema().variables(),
                    () -> HostEntry.runInitializer(module.loader(), name, entryState));
            pending.initialised(name);
            return;
        }
        for (var index = 0; index < variables.size(); index++) {
            var variable = variables.get(index);
            var what = "'" + name + "." + variable.name() + "'";
            pending.running(what, module, false);
            run(
                    pending,
                    what,
                    name,
                    variables.subList(index, variables.size()),
                    () -> VariableInitializers.run(module, variable, entryState));
            pending.initialised(module, variable);
        }
    }

    /// Runs `initialiser`, the initialiser of `what`, `'m.n'` or `module 'm'`, of phase 3 of a restore or a
    /// reload. A use of a pending variable that `pending` refused fails it, whether the initialiser returned
    /// or threw, since a boundary, such as Java code, may have caught the refusal. Otherwise a
    /// `NullPointerException` raised in script code or in the runtime's code a script called, whether it reached
    /// here as it is or as the cause of a `java exception` trap, becomes the failure of a read before an
    /// initialiser, naming the variables `pendingHere` of the module `moduleName`, whose initialisers had not run.
    ///
    /// @throws IllegalStateException if the initialiser used a variable before its initialiser ran
    private static void run(
            PendingVariables pending,
            String what,
            String moduleName,
            List<ModuleStateSchema.Variable> pendingHere,
            Runnable initialiser) {
        try {
            initialiser.run();
        } catch (BootstrapMethodError failure) {
            pending.requireNoUse(failure);
            throw failure;
        } catch (NullPointerException | ScriptTrap failure) {
            pending.requireNoUse(failure);
            var nullRead = nullReadIn(failure);
            if (nullRead == null) {
                throw failure;
            }
            var text = new BoundedText(BoundedText.MESSAGE_LENGTH);
            for (var index = 0; index < pendingHere.size() && !text.isFull(); index++) {
                text.append(index == 0 ? "'" : ", '")
                        .append(moduleName)
                        .append('.')
                        .append(pendingHere.get(index).name())
                        .append('\'');
            }
            throw new IllegalStateException(
                    "the initialiser of " + what + " raised a NullPointerException: " + READ_BEFORE_INITIALISER
                            + "; not initialised yet: " + text,
                    failure);
        }
        pending.requireNoUse(null);
    }

    /// Returns the `NullPointerException` that `failure` is or that its causes hold, raised in script code or in
    /// the runtime's code; `null` if there is none.
    private static @Nullable NullPointerException nullReadIn(RuntimeException failure) {
        Throwable cause = failure;
        for (var depth = 0; cause != null && depth < MAXIMUM_CAUSES; depth++) {
            if (cause instanceof NullPointerException exception && raisedByScript(exception)) {
                return exception;
            }
            if (cause instanceof ScriptTrap trap && trap.kind() != TrapKind.JAVA_EXCEPTION) {
                return null;
            }
            cause = cause.getCause();
        }
        return null;
    }

    private static boolean raisedByScript(NullPointerException exception) {
        var stack = exception.getStackTrace();
        if (stack.length == 0) {
            return false;
        }
        var top = stack[0];
        var loaderName = top.getClassLoaderName();
        return (loaderName != null && loaderName.startsWith(ScriptStacks.LOADER_NAME_PREFIX))
                || top.getClassName().startsWith(RUNTIME_PACKAGE);
    }

    /// Checks, once phase 3's initialisers ran, that the state of `runtime` holds no `null` where its type allows
    /// none: a walk as a save's first pass, linear in the state.
    ///
    /// @throws IllegalStateException if it holds one, naming where
    static void check(VmRuntime runtime) {
        var path = runtime.firstNull();
        if (path != null) {
            throw new IllegalStateException("'" + BoundedText.of(BoundedText.MESSAGE_LENGTH, path)
                    + "' holds null, which its type does not allow: " + READ_BEFORE_INITIALISER);
        }
    }
}
