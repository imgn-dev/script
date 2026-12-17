package be.imgn.script.internal.runtime;

import be.imgn.script.internal.runtime.VmRuntime.RestoredModule;
import be.imgn.script.internal.vm.GlobalEntry;
import be.imgn.script.internal.vm.ModuleStateSchema;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/// The variables whose initialisers phase 3 of a restore or a reload has still to run, and the first use of one of
/// them (milestone 7 design 5.13.9, plan amendment 144): what makes such a use fail where it happens, whatever the
/// variable's storage and whatever the code would do with the value.
///
/// Generated code reaches a cell only through the linkage constant of its class, which the JVM resolves once, at
/// the class's first use of the cell, by asking the unit's [ScriptClassLoader]; a handle the host takes on a
/// published variable reaches it through [Vm#variable][be.imgn.script.Vm#variable(String)]. Phase 3 binds its
/// registry around its initialisers, and both ask it then: a use of a cell whose initialiser has not run is
/// recorded and refused with an [IllegalStateException], which the JVM wraps in a `BootstrapMethodError` that no
/// script code catches. The classes of a reload that fails are discarded with it, and a restore that fails leaves
/// the VM unusable, so the constant that failed to resolve never serves again. A resolution outside phase 3 finds
/// no registry bound, and a resolved constant never asks again: ordinary reads cost nothing.
///
/// A variable stops being pending when its value is in its cells: once [VariableInitializers] wrote it, or, when
/// a module's whole initialiser runs, when that initialiser's own code resolves the cell, which only the
/// declaration's store can do first, since top-level code may use no variable before its declaration (E0239,
/// E0225); the store resolves the cell after the initialiser's value is computed.
final class PendingVariables {

    private static final ScopedValue<PendingVariables> CURRENT = ScopedValue.newInstance();

    private static final StackWalker STACK_WALKER = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);

    /// The pending variable of each cell; cells have identity equality.
    private final IdentityHashMap<Object, Variable> byCell = new IdentityHashMap<>();

    /// The initialiser running, `'m.n'` or `module 'm'`.
    private String running = "";

    /// The module whose whole initialiser runs, or `null` if a variable's initialiser runs.
    private @Nullable InstalledModule declaring;

    /// What the first use of a pending variable says happened, or `null` while there was none.
    private @Nullable String violation;

    /// Runs `phase` with this registry bound: on the calling thread, which runs every script call of the VM.
    void bindDuring(Runnable phase) {
        ScopedValue.where(CURRENT, this).run(phase);
    }

    /// Adds the variables of `modules` whose initialisers have still to run: for each module, those `initialisers`
    /// lists under its name, or all its variables if it lists none, its whole initialiser then running. Returns
    /// whether any initialiser runs.
    boolean addModules(List<RestoredModule> modules, Map<String, List<ModuleStateSchema.Variable>> initialisers) {
        var anyRuns = false;
        for (var restored : modules) {
            var module = restored.module();
            var variables = initialisers.get(module.name());
            anyRuns |= variables == null || !variables.isEmpty();
            add(module, variables == null ? module.schema().variables() : variables);
        }
        return anyRuns;
    }

    /// Adds the variables `variables` of the module `module`, whose initialisers have still to run.
    private void add(InstalledModule module, List<ModuleStateSchema.Variable> variables) {
        for (var variable : variables) {
            var cells = new ArrayList<>();
            variable.cellNames().forEach(cellName -> cells.add(module.links().cell(cellName)));
            var pending = new Variable(module.name(), module.name() + "." + variable.name(), List.copyOf(cells));
            cells.forEach(cell -> byCell.put(cell, pending));
        }
    }

    /// Records that `what`, `'m.n'`, the initialiser of one variable of `module`, or `module 'm'`, the whole
    /// initialiser of `module` if `whole`, runs from now on.
    void running(String what, InstalledModule module, boolean whole) {
        running = what;
        declaring = whole ? module : null;
    }

    /// Records that the variable `variable` of the module `module` holds its value.
    void initialised(InstalledModule module, ModuleStateSchema.Variable variable) {
        for (var cellName : variable.cellNames()) {
            byCell.remove(module.links().cell(cellName));
        }
    }

    /// Records that every variable of the module `moduleName` holds its value, its whole initialiser having run.
    void initialised(String moduleName) {
        byCell.values().removeIf(variable -> variable.module().equals(moduleName));
    }

    /// Throws the failure of the first use of a pending variable, if there was one, caused by `failure`, the
    /// throwable the initialiser ended with, or `null` if it returned.
    ///
    /// @throws IllegalStateException if there was one
    void requireNoUse(@Nullable Throwable failure) {
        var message = violation;
        if (message != null) {
            throw new IllegalStateException(message, failure);
        }
    }

    /// Checks the resolution of `entry`, an entry of the linkage table of `loader`, by a class of that loader: if
    /// phase 3 runs and `entry` is the cell of a variable whose initialiser has not run, the use fails, unless
    /// `loader`'s whole initialiser declares the variable there.
    ///
    /// @throws IllegalStateException if the use fails
    static void checkResolution(ScriptClassLoader loader, Object entry) {
        if (CURRENT.isBound()) {
            CURRENT.get().resolve(loader, entry);
        }
    }

    /// Checks that the host may take a handle on `entry`, a global variable: if phase 3 runs and a module
    /// published it, its initialiser must have run, as at an installation, which publishes it only then.
    ///
    /// @throws IllegalStateException if it has not
    static void checkHostUse(GlobalEntry entry) {
        if (CURRENT.isBound()) {
            var pending = CURRENT.get();
            pending.use(
                    entry.scalarCells().isEmpty()
                            ? entry.cell()
                            : entry.scalarCells().getFirst());
        }
    }

    /// Checks that the host may read `cell`, the first cell of a module variable, by
    /// [Vm#value][be.imgn.script.Vm#value(String, String)]: if phase 3 runs, the variable's initialiser must
    /// have run.
    ///
    /// @throws IllegalStateException if it has not
    static void checkHostRead(Object cell) {
        if (CURRENT.isBound()) {
            CURRENT.get().use(cell);
        }
    }

    private void resolve(ScriptClassLoader loader, Object entry) {
        var variable = byCell.get(entry);
        if (variable == null) {
            return;
        }
        var module = declaring;
        if (module != null
                && loader == module.loader()
                && variable.module().equals(module.name())
                && declaredByInitialiser(loader)) {
            variable.cells().forEach(byCell::remove);
            return;
        }
        use(entry);
    }

    private void use(Object cell) {
        var variable = byCell.get(cell);
        if (variable == null) {
            return;
        }
        var message = "the initialiser of " + running + " used '" + variable.name() + "' before its initialiser ran";
        if (violation == null) {
            violation = message;
        }
        throw new IllegalStateException(message);
    }

    /// Returns whether the innermost script frame of the calling thread runs the body of the module initialiser
    /// of `loader`: `$initialize` or one of its parts, not a function or a lambda it calls.
    private static boolean declaredByInitialiser(ScriptClassLoader loader) {
        return STACK_WALKER.walk(frames -> frames.filter(
                        frame -> frame.getDeclaringClass().getClassLoader() instanceof ScriptClassLoader)
                .findFirst()
                .filter(frame -> frame.getDeclaringClass().getClassLoader() == loader
                        && ScriptStacks.isInitializerBody(frame.getMethodName()))
                .isPresent());
    }

    /// A variable whose initialiser has not run.
    ///
    /// @param module the name of its module
    /// @param name its name, `m.n`
    /// @param cells its cells
    private record Variable(String module, String name, List<Object> cells) {}
}
