package be.imgn.script.internal.save;

import be.imgn.script.HostColumn;
import be.imgn.script.internal.runtime.support.ColumnStorage;
import be.imgn.script.internal.runtime.support.CoroutineHandle;
import be.imgn.script.internal.runtime.support.FunctionSlot;
import be.imgn.script.internal.runtime.support.MapStorage;
import be.imgn.script.internal.runtime.support.Subscription;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.vm.ModuleStateSchema;
import java.util.List;
import java.util.OptionalLong;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/// What the writer of a save reads of a VM (milestone 7 plan refinement 3), read-only, between calls: the
/// runtime implements it, so that nothing package-private of the runtime becomes public. The writer never
/// changes the VM through it.
public interface VmStateView {

    /// Returns the installed modules, in position order: the order their installations began.
    List<ModuleState> modules();

    /// Returns the description the VM kept of the function of `slot`, a retired slot (milestone 6 design 2.5,
    /// milestone 7 design B5, 11.2), then of its enclosing functions, innermost first: the schema of the failed
    /// installation or of the replaced installation it belonged to, or the save a restore or reload loaded it
    /// from; `null` if none was kept.
    @Nullable
    List<SavedFunction> retiredFunction(FunctionSlot slot);

    /// Returns the writable host variables the host defined, sorted by path in UTF-16 order (design 4.4, D1).
    List<HostVariableState> hostVariables();

    /// Returns the event registries, in the order the engine declares its events.
    List<RegistryState> registries();

    /// Returns the state of the VM's random generator (design 4.9), empty for a VM of an engine without the
    /// built-in generator, whose save holds no generator state.
    OptionalLong generatorState();

    /// Returns the host arrays the engine opts into saves (K8), sorted by name.
    List<HostArrayState> savedHostArrays();

    /// Returns the text of the key of entry `entry` of `map`, as a path names it.
    String keyText(MapStorage map, int entry);

    /// Returns the engine's codecs.
    CodecTable codecs();

    /// Returns the script name of `javaClass` if the engine declares it, `null` otherwise.
    @Nullable
    String declaredScriptName(Class<?> javaClass);

    /// Returns the clock of the VM's scheduler, in seconds (milestone 10 design 3.2).
    double clock();

    /// Returns the number of ticks so far.
    long ticks();

    /// Returns the ticks per second of the VM's clock, or 0 if it counts seconds.
    int ticksPerSecond();

    /// Returns the handles of the live coroutines, in start order (milestone 10 design 6.1).
    List<CoroutineHandle> liveCoroutines();

    /// An installed module.
    ///
    /// @param name its name
    /// @param schema its state schema
    /// @param cells its cell of each linkage name of its variables' scalars
    /// @param index its index, which its coroutines record as their starting module's (milestone 10 design 7.2)
    record ModuleState(String name, ModuleStateSchema schema, Function<String, Object> cells, int index) {}

    /// A writable host variable.
    ///
    /// @param path its path
    /// @param type its type
    /// @param saved whether its value is saved: whether its type is a script-value type, rather than a Java
    ///     type or a struct with a Java-typed field (design 3.1)
    /// @param cells its cells, one per scalar of its type's layout, in layout order
    record HostVariableState(String path, Type type, boolean saved, List<Object> cells) {

        public HostVariableState {
            cells = List.copyOf(cells);
        }
    }

    /// The registry of an event.
    ///
    /// @param path the event's path
    /// @param parameterTypes its parameter types
    /// @param entries its entries, in dispatch order
    record RegistryState(String path, List<Type> parameterTypes, List<Subscription> entries) {

        public RegistryState {
            parameterTypes = List.copyOf(parameterTypes);
            entries = List.copyOf(entries);
        }
    }

    /// A host array the engine opts into saves.
    ///
    /// @param name its path
    /// @param elementType the type of its elements
    /// @param columns its columns, in layout order
    /// @param storage the storage the VM holds for it, whose columns are the arrays the host bound
    record HostArrayState(String name, Type elementType, List<HostColumn> columns, ColumnStorage storage) {

        public HostArrayState {
            columns = List.copyOf(columns);
        }
    }
}
