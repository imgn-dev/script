package be.imgn.script.internal.runtime;

import be.imgn.script.ConsoleResult;
import be.imgn.script.internal.compiler.CompilationResult;
import be.imgn.script.internal.compiler.LinkageRequest;
import be.imgn.script.internal.inspect.InspectionText;
import be.imgn.script.internal.inspect.ValueWalker;
import be.imgn.script.internal.save.CellScalars;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.CompilingModule;
import be.imgn.script.internal.vm.DefinitionRecord;
import be.imgn.script.internal.vm.ModuleStateSchema;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandleProxies;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/// A snippet installed in a VM (milestone 2 design 6.4, 6.6): its unit's class loader, a handle on its method, and the
/// definitions it linked against. It is valid while each of those definitions is current, and, for a snippet in a
/// module's scope, while the installation it was compiled against is the module's (milestone 9 design 5.2); the VM's
/// snippet cache and the slots of the handles that target it are all that keep it alive. Used on its VM's thread only.
final class InstalledSnippet {

    private static final MethodType BOXED_RESULT_TYPE = MethodType.methodType(Object.class);

    /// The type and the text a console shows for a snippet without a value.
    private static final String UNIT_TEXT = BuiltinType.UNIT.displayName();

    private final CompilationResult compiled;
    private final ScriptClassLoader loader;
    private final MethodHandle method;
    private final List<DefinitionRecord> records;
    private final HostEntryState entryState;
    private final EntryPoint entryPoint;

    /// The installation of the module whose scope the snippet was compiled in, `null` for the global scope.
    private final @Nullable InstalledModule scope;

    /// The cells of a console snippet's hidden result, in layout order; empty for any other snippet, and for one
    /// whose result follows code that never completes, which no code writes.
    private final List<Object> resultCells;

    private @Nullable Supplier<?> evaluator;
    private @Nullable Runnable consoleRunner;

    /// Creates the installation of a snippet.
    ///
    /// @param compiled what compiling the snippet produced
    /// @param loader the class loader of its unit
    /// @param method its static method `$snippet`, of type `()R`, `R` the JVM type of its result
    /// @param records the definition of each of its dependencies when it was installed, constants included (plan
    ///     amendment 18)
    /// @param entryState the state of the VM it is installed in, which its host entry keeps consistent
    /// @param entryPoint the entry point its evaluations and console runs enter the VM as (milestone 9 design 4.1)
    /// @param scope the installation of the module whose scope it was compiled in, `null` for the global scope
    InstalledSnippet(
            CompilationResult compiled,
            ScriptClassLoader loader,
            MethodHandle method,
            List<DefinitionRecord> records,
            HostEntryState entryState,
            EntryPoint entryPoint,
            @Nullable InstalledModule scope) {
        this.compiled = compiled;
        this.loader = loader;
        this.method = method;
        this.records = List.copyOf(records);
        this.entryState = entryState;
        this.entryPoint = entryPoint;
        this.scope = scope;
        this.resultCells = resultCellsOf(compiled, loader.linkageTable());
    }

    /// Returns what compiling the snippet produced.
    CompilationResult compiled() {
        return compiled;
    }

    /// Returns the class loader of the snippet's unit.
    ScriptClassLoader loader() {
        return loader;
    }

    /// Returns the snippet's static method `$snippet`, of type `()R`, `R` the JVM type of its result.
    MethodHandle method() {
        return method;
    }

    /// Returns the definition of each of the snippet's dependencies when it was installed.
    List<DefinitionRecord> records() {
        return records;
    }

    /// Returns the installation of the module whose scope the snippet was compiled in, `null` for the global scope.
    @Nullable
    InstalledModule scope() {
        return scope;
    }

    /// Returns the entry through which `evaluate` runs this snippet: a host entry whose result is boxed (`null`
    /// without a value). Built at the first evaluation and kept, so that evaluating a cached text creates no
    /// adapter and no proxy. It calls this installation only, and the VM's cache never returns an installation
    /// whose definitions are no longer current, so a stale snippet is never evaluated through it.
    Supplier<?> evaluator() {
        var current = evaluator;
        if (current == null) {
            // asType boxes the result, and turns no value into null. A proxy calls the handle without the engine's
            // Java code catching Throwable, as invoking it directly would require.
            var call = HostEntry.wrap(method, entryState, entryPoint).asType(BOXED_RESULT_TYPE);
            current = MethodHandleProxies.asInterfaceInstance(Supplier.class, call);
            evaluator = current;
        }
        return current;
    }

    /// Runs this snippet, compiled for a console (milestone 9 design 5.2), and returns its result's static type and
    /// inspection text (design 2.2), `()` for both without a value. Its hidden result's cells are emptied however
    /// the run ends, so that no counted object stays held.
    ///
    /// @throws be.imgn.script.ScriptTrap if the snippet traps
    ConsoleResult runInConsole() {
        try {
            consoleRunner().run();
            var variable = compiled.consoleResult();
            if (variable == null) {
                return new ConsoleResult(UNIT_TEXT, UNIT_TEXT);
            }
            var inScope = scope;
            return inScope == null
                    ? CompilingModule.outsideEveryModule(() -> render(variable))
                    : CompilingModule.compile(inScope.name(), () -> render(variable));
        } finally {
            emptyResultCells();
        }
    }

    /// Returns the console result of `variable`, the hidden result, whose types are named as the scope names them.
    private ConsoleResult render(ModuleStateSchema.Variable variable) {
        var type = variable.type();
        var text = InspectionText.of(
                new ValueWalker(),
                type,
                new CellScalars(resultCells),
                InspectionBuilder.consecutive(resultCells.size()),
                0);
        return new ConsoleResult(type.displayName(), text);
    }

    private Runnable consoleRunner() {
        var current = consoleRunner;
        if (current == null) {
            current = MethodHandleProxies.asInterfaceInstance(
                    Runnable.class, HostEntry.wrap(method, entryState, entryPoint));
            consoleRunner = current;
        }
        return current;
    }

    /// Empties the cells of the hidden result, as [VmRuntime#emptyCells] empties cells that are no state.
    private void emptyResultCells() {
        VmRuntime.emptyCells(resultCells, entryState);
    }

    /// Returns the cells of the hidden result of `compiled`, a console snippet's, which `linkageTable` holds, in the
    /// order of its scalars; none for any other snippet. A result that follows code that never completes
    /// normally (`while true {} 1`) is written by no code, so the unit links none of its cells: it has none
    /// either, and since running the snippet never reaches the result, nothing reads them.
    private static List<Object> resultCellsOf(CompilationResult compiled, List<Object> linkageTable) {
        var variable = compiled.consoleResult();
        if (variable == null) {
            return List.of();
        }
        // Looked up only, never iterated.
        var cellsByName = new HashMap<String, Object>();
        var linkage = compiled.linkage();
        for (var index = 0; index < linkage.size(); index++) {
            if (linkage.get(index) instanceof LinkageRequest.ModuleVariable cellRequest) {
                cellsByName.put(cellRequest.name(), linkageTable.get(index));
            }
        }
        var cells = new ArrayList<Object>();
        for (var cellName : variable.cellNames()) {
            var cell = cellsByName.get(cellName);
            if (cell == null) {
                return List.of();
            }
            cells.add(cell);
        }
        return List.copyOf(cells);
    }
}
