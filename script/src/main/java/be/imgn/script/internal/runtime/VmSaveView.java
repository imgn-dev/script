package be.imgn.script.internal.runtime;

import be.imgn.script.internal.java.DeclaredClass;
import be.imgn.script.internal.runtime.InstalledModule.State;
import be.imgn.script.internal.runtime.support.MapStorage;
import be.imgn.script.internal.save.CodecTable;
import be.imgn.script.internal.save.SavedFunction;
import be.imgn.script.internal.save.VmStateView;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.NullableType;
import be.imgn.script.internal.semantics.OptionType;
import be.imgn.script.internal.semantics.StructType;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.vm.GlobalEntry;
import be.imgn.script.internal.vm.ModuleStateSchema;
import be.imgn.script.internal.vm.Signature.VariableSignature;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/// What a save reads of one VM (milestone 7 plan refinement 3): its installed modules in position order, the
/// schemas of its failed installations, its writable host variables, its registries, its generator, the host
/// arrays its engine opts in, and its engine's codecs and declared classes. Read-only; made for one save,
/// between calls.
final class VmSaveView implements VmStateView {

    private final VmRuntime runtime;
    private final Map<String, InstalledModule> modules;
    private final Map<String, ModuleStateSchema> retiredSchemas;

    /// Creates the view of `runtime`, whose modules, by name in the order their installations began, are
    /// `modules`, and whose failed installations' schemas are `retiredSchemas`.
    VmSaveView(VmRuntime runtime, Map<String, InstalledModule> modules, Map<String, ModuleStateSchema> retiredSchemas) {
        this.runtime = runtime;
        this.modules = modules;
        this.retiredSchemas = retiredSchemas;
    }

    @Override
    public List<ModuleState> modules() {
        var states = new ArrayList<ModuleState>();
        for (var module : modules.values()) {
            if (module.state() != State.INSTALLED) {
                throw new IllegalStateException("cannot save: module '" + module.name() + "' is being installed");
            }
            var links = module.links();
            states.add(new ModuleState(module.name(), module.schema(), links::cell));
        }
        return states;
    }

    @Override
    public @Nullable ModuleStateSchema retiredSchema(String moduleName) {
        return retiredSchemas.get(moduleName);
    }

    @Override
    public @Nullable SavedFunction restoredUnavailable(FunctionIdentity identity) {
        return runtime.restoredUnavailable(identity);
    }

    @Override
    public List<HostVariableState> hostVariables() {
        var states = new ArrayList<HostVariableState>();
        for (var entry : runtime.globals().writableHostVariables()) {
            var type = ((VariableSignature) entry.record().signature()).type();
            states.add(new HostVariableState(entry.record().path(), type, isScriptValueType(type), cellsOf(entry)));
        }
        return states;
    }

    private static List<Object> cellsOf(GlobalEntry entry) {
        return entry.scalarCells().isEmpty() ? List.of(entry.cell()) : entry.scalarCells();
    }

    /// Returns whether the values of `type` are script values a save holds (design 3.1): `i32`, `f32`, `bool`,
    /// `string`, `string?`, or a struct whose fields, at any depth, are of such types or `Option`s of such
    /// structs; not a Java type, nor a struct with a field of one.
    static boolean isScriptValueType(Type type) {
        var pending = new ArrayDeque<Type>();
        pending.push(type);
        while (!pending.isEmpty()) {
            switch (pending.pop()) {
                case BuiltinType.I32, BuiltinType.F32, BuiltinType.BOOL, BuiltinType.STRING -> {
                    // A script value.
                }
                case NullableType(var base) when base == BuiltinType.STRING -> {
                    // A script value.
                }
                case OptionType(var valueType) -> pending.push(valueType);
                case StructType struct -> struct.symbol().fields().forEach(field -> pending.push(field.type()));
                default -> {
                    return false;
                }
            }
        }
        return true;
    }

    @Override
    public List<RegistryState> registries() {
        var events = runtime.engineState().definitions().events();
        var states = new ArrayList<RegistryState>();
        for (var registry : runtime.events().registries()) {
            var signature = events.lookup(registry.path());
            if (signature == null) {
                throw new IllegalStateException("cannot save: the engine declares no event '" + registry.path() + "'");
            }
            states.add(new RegistryState(registry.path(), signature.parameterTypes(), List.of(registry.snapshot())));
        }
        return states;
    }

    @Override
    public long generatorState() {
        return runtime.random().state();
    }

    @Override
    public List<HostArrayState> savedHostArrays() {
        var states = new ArrayList<HostArrayState>();
        for (var name : runtime.engineState().saveConfiguration().savedHostArrays()) {
            var binding = runtime.hostArrays().get(name);
            if (binding == null) {
                throw new IllegalStateException("cannot save: the engine declares no host array '" + name + "'");
            }
            var elementType = binding.signature().elementType();
            states.add(new HostArrayState(name, elementType, binding.columns(), binding.storage()));
        }
        return states;
    }

    @Override
    public String keyText(MapStorage map, int entry) {
        return VmCounts.keyText(map, entry);
    }

    @Override
    public CodecTable codecs() {
        return runtime.engineState().saveConfiguration().codecs();
    }

    @Override
    public @Nullable String declaredScriptName(Class<?> javaClass) {
        return runtime.engineState()
                .javaClasses()
                .declaredClassOf(javaClass)
                .map(DeclaredClass::scriptName)
                .orElse(null);
    }
}
