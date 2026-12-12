package be.imgn.script.internal.save;

import be.imgn.script.HostColumn;
import be.imgn.script.internal.runtime.FunctionIdentity;
import be.imgn.script.internal.runtime.support.ColumnStorage;
import be.imgn.script.internal.runtime.support.MapStorage;
import be.imgn.script.internal.runtime.support.Subscription;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.vm.ModuleStateSchema;
import java.util.List;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/// What the writer of a save reads of a VM (milestone 7 plan refinement 3), read-only, between calls: the
/// runtime implements it, so that nothing package-private of the runtime becomes public. The writer never
/// changes the VM through it.
public interface VmStateView {

    /// Returns the installed modules, in position order: the order their installations began.
    List<ModuleState> modules();

    /// Returns the state schema of the last installation of the module `moduleName` that failed and retired its
    /// function slots (milestone 6 design 2.5), whose values VM state may still hold as unavailable values;
    /// `null` if none failed.
    @Nullable
    ModuleStateSchema retiredSchema(String moduleName);

    /// Returns the function `identity` as a restore described it for its unavailable slot (design B5, 10.1), whose
    /// module the VM may not know; `null` if no restore made one.
    @Nullable
    SavedFunction restoredUnavailable(FunctionIdentity identity);

    /// Returns the writable host variables the host defined, sorted by path in UTF-16 order (design 4.4, D1).
    List<HostVariableState> hostVariables();

    /// Returns the event registries, in the order the engine declares its events.
    List<RegistryState> registries();

    /// Returns the state of the VM's random generator (design 4.9).
    long generatorState();

    /// Returns the host arrays the engine opts into saves (K8), sorted by name.
    List<HostArrayState> savedHostArrays();

    /// Returns the text of the key of entry `entry` of `map`, as a path names it.
    String keyText(MapStorage map, int entry);

    /// Returns the engine's codecs.
    CodecTable codecs();

    /// Returns the script name of `javaClass` if the engine declares it, `null` otherwise.
    @Nullable
    String declaredScriptName(Class<?> javaClass);

    /// An installed module.
    ///
    /// @param name its name
    /// @param schema its state schema
    /// @param cells its cell of each linkage name of its variables' scalars
    record ModuleState(String name, ModuleStateSchema schema, Function<String, Object> cells) {}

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
