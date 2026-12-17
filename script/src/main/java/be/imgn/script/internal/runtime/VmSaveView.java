package be.imgn.script.internal.runtime;

import be.imgn.script.internal.java.DeclaredClass;
import be.imgn.script.internal.runtime.InstalledModule.State;
import be.imgn.script.internal.runtime.support.CoroutineHandle;
import be.imgn.script.internal.runtime.support.FunctionSlot;
import be.imgn.script.internal.runtime.support.MapStorage;
import be.imgn.script.internal.save.CodecTable;
import be.imgn.script.internal.save.SavedFunction;
import be.imgn.script.internal.save.VmStateView;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.NullableType;
import be.imgn.script.internal.semantics.OptionType;
import be.imgn.script.internal.semantics.StructType;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.vm.Signature.VariableSignature;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;
import org.jspecify.annotations.Nullable;

/// What a save reads of one VM (milestone 7 plan refinement 3): the roots of its state ([VmRoots]), its installed
/// modules in position order, its writable host variables, its registries, its generator and the host arrays its
/// engine opts in, then the descriptions it kept of its retired slots' functions, and its engine's codecs and
/// declared classes. Read-only; made for one save, between calls.
final class VmSaveView implements VmStateView {

    private final VmRuntime runtime;
    private final VmRoots roots;

    /// Creates the view of `runtime`, whose state's roots are `roots`.
    VmSaveView(VmRuntime runtime, VmRoots roots) {
        this.runtime = runtime;
        this.roots = roots;
    }

    @Override
    public List<ModuleState> modules() {
        var states = new ArrayList<ModuleState>();
        for (var module : roots.modules()) {
            if (module.state() != State.INSTALLED) {
                throw new IllegalStateException("cannot save: module '" + module.name() + "' is being installed");
            }
            var links = module.links();
            states.add(new ModuleState(module.name(), module.schema(), links::cell, links.moduleIndex()));
        }
        return states;
    }

    @Override
    public @Nullable List<SavedFunction> retiredFunction(FunctionSlot slot) {
        return runtime.retiredFunction(slot);
    }

    @Override
    public List<HostVariableState> hostVariables() {
        var states = new ArrayList<HostVariableState>();
        for (var entry : roots.hostVariables()) {
            var type = ((VariableSignature) entry.record().signature()).type();
            states.add(new HostVariableState(
                    entry.record().path(), type, isScriptValueType(type), VmRoots.cellsOfHostVariable(entry)));
        }
        return states;
    }

    /// Returns whether the values of `type` are script values a save holds (design 3.1): `i32`, `i64`, `f32`, `bool`,
    /// `string`, `string?`, or a struct whose fields, at any depth, are of such types or `Option`s of such
    /// structs; not a Java type, nor a struct with a field of one.
    static boolean isScriptValueType(Type type) {
        var pending = new ArrayDeque<Type>();
        pending.push(type);
        while (!pending.isEmpty()) {
            switch (pending.pop()) {
                case BuiltinType.I32, BuiltinType.I64, BuiltinType.F32, BuiltinType.BOOL, BuiltinType.STRING -> {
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
        for (var registry : roots.registries()) {
            var signature = events.lookup(registry.path());
            if (signature == null) {
                throw new IllegalStateException("cannot save: the engine declares no event '" + registry.path() + "'");
            }
            states.add(new RegistryState(registry.path(), signature.parameterTypes(), List.of(registry.entries())));
        }
        return states;
    }

    @Override
    public OptionalLong generatorState() {
        return runtime.engineState().definitions().builtInRandom()
                ? OptionalLong.of(roots.generator().state())
                : OptionalLong.empty();
    }

    @Override
    public List<HostArrayState> savedHostArrays() {
        var states = new ArrayList<HostArrayState>();
        for (var binding : roots.savedHostArrays()) {
            var elementType = binding.signature().elementType();
            states.add(new HostArrayState(binding.name(), elementType, binding.columns(), binding.storage()));
        }
        return states;
    }

    @Override
    public double clock() {
        return runtime.scheduler().clock();
    }

    @Override
    public long ticks() {
        return runtime.scheduler().ticks();
    }

    @Override
    public int ticksPerSecond() {
        return runtime.scheduler().ticksPerSecond();
    }

    @Override
    public List<CoroutineHandle> liveCoroutines() {
        var handles = new ArrayList<CoroutineHandle>();
        for (var frame : runtime.scheduler().liveCoroutines()) {
            handles.add(frame.handle());
        }
        return handles;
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
