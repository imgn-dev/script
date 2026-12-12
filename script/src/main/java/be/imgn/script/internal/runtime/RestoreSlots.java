package be.imgn.script.internal.runtime;

import be.imgn.script.internal.runtime.support.CaptureLayout;
import be.imgn.script.internal.runtime.support.ColumnShape;
import be.imgn.script.internal.runtime.support.ColumnStorage;
import be.imgn.script.internal.runtime.support.FunctionSlot;
import be.imgn.script.internal.runtime.support.FunctionValue;
import be.imgn.script.internal.runtime.support.MapStorage;
import be.imgn.script.internal.runtime.support.Storage;
import be.imgn.script.internal.runtime.support.Subscription;
import be.imgn.script.internal.save.CodecTable;
import be.imgn.script.internal.save.SlotProvider;
import be.imgn.script.internal.semantics.CaptureShape;
import be.imgn.script.internal.semantics.FunctionType;
import be.imgn.script.internal.semantics.JavaClassType;
import be.imgn.script.internal.semantics.OpaqueType;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.vm.Signature;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/// What the decoding of a save binds through in a VM being restored (milestone 7 plan refinement 3, design 10.1
/// phase 1): one [ModuleLinks] per restoring module, whose immortal values the installation then uses; the slots
/// of the lambdas whose values the save holds, the path values and the unavailable slots, all created unlinked;
/// the empty constants; and the VM's events, host variables, codecs, classes and host arrays. It changes nothing
/// in the VM: the installation of phase 2 links and attaches what it made. Every map is looked up only.
public final class RestoreSlots implements SlotProvider {

    private final VmRuntime runtime;
    private final Map<String, ModuleLinks> links = new HashMap<>();
    private final Map<FunctionIdentity, FunctionSlot> lambdaSlots = new HashMap<>();
    private final Map<String, FunctionValue> pathValues = new HashMap<>();
    private final Map<String, ColumnShape> shapes = new HashMap<>();
    private final Map<String, Storage> emptyStorages = new HashMap<>();

    /// The unavailable slots made, in the order they were made, each with its function type.
    private final List<UnavailableSlot> unavailableSlots = new ArrayList<>();

    RestoreSlots(VmRuntime runtime) {
        this.runtime = runtime;
    }

    /// Returns the links of the restoring module `moduleName`, created the first time.
    ModuleLinks links(String moduleName) {
        return links.computeIfAbsent(moduleName, ModuleLinks::new);
    }

    /// Returns the unavailable slots made, in the order they were made.
    public List<UnavailableSlot> unavailableSlots() {
        return List.copyOf(unavailableSlots);
    }

    @Override
    public FunctionValue constantValue(FunctionIdentity identity) {
        return links(identity.module()).ownValue(identity);
    }

    @Override
    public FunctionSlot lambdaSlot(FunctionIdentity identity, CaptureShape shape) {
        return lambdaSlots.computeIfAbsent(
                identity, _ -> FunctionSlot.unlinked(identity, FunctionConstants.layoutOf(shape)));
    }

    @Override
    public @Nullable FunctionType globalFunctionType(String path) {
        var definition = runtime.globals().scope().lookup(path);
        if (definition == null) {
            return null;
        }
        return switch (definition.signature()) {
            case Signature.FunctionSignature function ->
                new FunctionType(function.parameterTypes(), function.returnType());
            case Signature.ScriptFunctionSignature function ->
                new FunctionType(function.parameterTypes(), function.returnType());
            default -> null;
        };
    }

    @Override
    public FunctionValue pathValue(String path) {
        return pathValues.computeIfAbsent(
                path,
                _ -> FunctionSlot.unlinked(FunctionIdentity.globalPath(path), CaptureLayout.none())
                        .immortalValue());
    }

    @Override
    public FunctionValue unavailableValue(FunctionIdentity identity, FunctionType type) {
        var slot = FunctionSlot.unlinked(identity, CaptureLayout.none());
        unavailableSlots.add(new UnavailableSlot(slot, type));
        return slot.immortalValue();
    }

    @Override
    public ColumnShape shape(String descriptor) {
        return shapes.computeIfAbsent(descriptor, ColumnShape::new);
    }

    @Override
    public Storage emptyStorage(String descriptor) {
        return emptyStorages.computeIfAbsent(descriptor, _ -> {
            var shape = shape(descriptor);
            return shape.isMap() ? MapStorage.createEmpty(shape) : ColumnStorage.createEmpty(shape);
        });
    }

    @Override
    public @Nullable List<Type> eventParameterTypes(String path) {
        var signature = runtime.engineState().definitions().events().lookup(path);
        return signature == null ? null : signature.parameterTypes();
    }

    @Override
    public Subscription subscription(
            String path, FunctionValue handler, String owner, long installation, long sequence) {
        return runtime.events().registry(path).loadedSubscription(handler, owner, installation, sequence);
    }

    @Override
    public HostVariable hostVariable(String path) {
        var definition = runtime.globals().scope().lookup(path);
        if (definition == null) {
            return new HostVariable(HostVariable.Status.MISSING, null);
        }
        return switch (definition.signature()) {
            case Signature.VariableSignature variable
            when variable.readOnly() -> new HostVariable(HostVariable.Status.READ_ONLY, variable.type());
            case Signature.VariableSignature variable ->
                new HostVariable(
                        VmSaveView.isScriptValueType(variable.type())
                                ? HostVariable.Status.WRITABLE
                                : HostVariable.Status.JAVA_TYPED,
                        variable.type());
            case Signature.ConstantSignature constant ->
                new HostVariable(HostVariable.Status.CONSTANT, constant.type());
            default -> new HostVariable(HostVariable.Status.MISSING, null);
        };
    }

    @Override
    public CodecTable codecs() {
        return runtime.engineState().saveConfiguration().codecs();
    }

    @Override
    public @Nullable Type declaredClassType(String scriptName) {
        for (var declared : runtime.engineState().javaClasses().declaredClasses()) {
            if (declared.scriptName().equals(scriptName)) {
                return new JavaClassType(declared);
            }
        }
        return null;
    }

    @Override
    public @Nullable Type opaqueType(String binaryName) {
        for (var boundary : runtime.engineState().javaClasses().boundaryTypes()) {
            if (boundary.getName().equals(binaryName)) {
                return new OpaqueType(boundary);
            }
        }
        return null;
    }

    @Override
    public @Nullable HostArray hostArray(String name) {
        var binding = runtime.hostArrays().get(name);
        if (binding == null) {
            return null;
        }
        var saved = runtime.engineState().saveConfiguration().savedHostArrays().contains(name);
        return new HostArray(binding.signature().elementType(), binding.columns(), saved, binding.boundCapacity());
    }

    /// An unavailable slot (design B5), which the installation links to a target that traps.
    ///
    /// @param slot the slot
    /// @param type the function type of its values
    public record UnavailableSlot(FunctionSlot slot, FunctionType type) {}
}
