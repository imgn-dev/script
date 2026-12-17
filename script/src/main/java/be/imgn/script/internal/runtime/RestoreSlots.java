package be.imgn.script.internal.runtime;

import be.imgn.script.internal.runtime.support.CaptureLayout;
import be.imgn.script.internal.runtime.support.ColumnShape;
import be.imgn.script.internal.runtime.support.CoroutineFrame;
import be.imgn.script.internal.runtime.support.CoroutineHandle;
import be.imgn.script.internal.runtime.support.FunctionSlot;
import be.imgn.script.internal.runtime.support.FunctionValue;
import be.imgn.script.internal.runtime.support.Storage;
import be.imgn.script.internal.runtime.support.Subscription;
import be.imgn.script.internal.save.CodecTable;
import be.imgn.script.internal.save.SavedFunction;
import be.imgn.script.internal.save.SlotProvider;
import be.imgn.script.internal.semantics.CaptureShape;
import be.imgn.script.internal.semantics.FunctionType;
import be.imgn.script.internal.semantics.JavaClassType;
import be.imgn.script.internal.semantics.OpaqueType;
import be.imgn.script.internal.semantics.StructType;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.vm.Signature;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/// What the decoding of a save binds through in a VM being restored (milestone 7 plan refinement 3, design 10.1
/// phase 1): one [ModuleLinks] per restoring module, whose immortal values the installation then uses; the slots
/// of the lambdas whose values the save holds, the path values and the unavailable slots, all created unlinked;
/// the VM-wide empty constants; and the VM's events, host variables, codecs, classes and host arrays. It changes
/// nothing in the VM but the empty constants it creates on demand: the installation of phase 2 links and attaches
/// what it made. For the round trip of a reload (milestone 7 design 11.4), the modules the reload keeps bind
/// through their installed links instead, a value of theirs it makes linked at once from the module's function
/// table, and a path the VM has a value of binds to that value.
public final class RestoreSlots implements SlotProvider {

    private final VmRuntime runtime;

    /// The links of each restoring module asked for, by name, in the order they were first asked for.
    private final Map<String, ModuleLinks> links = new LinkedHashMap<>();

    /// The value of each global path asked for, by path, in the order they were first asked for.
    private final Map<String, FunctionValue> pathValues = new LinkedHashMap<>();

    /// The immortal value of each function of a restoring module asked for, by identity, in the order they
    /// were first asked for.
    private final Map<FunctionIdentity, FunctionValue> constantValues = new LinkedHashMap<>();

    /// The unavailable slots made, by description, in the order they were made.
    private final Map<SavedFunction, UnavailableSlot> unavailableSlots = new LinkedHashMap<>();

    /// The installed modules a reload keeps, by name, whose installed links the round trip binds through
    /// (milestone 7 design 11.4); empty for a restore. Looked up only.
    private final Map<String, InstalledModule> installed;

    /// What the reload does to the global definitions, whose paths' types and values the round trip binds to as
    /// they will be (milestone 7 design 11.2); `null` for a restore.
    private final @Nullable ReloadPublications publications;

    RestoreSlots(VmRuntime runtime) {
        this.runtime = runtime;
        this.installed = Map.of();
        this.publications = null;
    }

    RestoreSlots(VmRuntime runtime, Map<String, InstalledModule> installed, ReloadPublications publications) {
        this.runtime = runtime;
        this.installed = Map.copyOf(installed);
        this.publications = publications;
    }

    /// Returns the links of the restoring module `moduleName`, created the first time.
    ModuleLinks links(String moduleName) {
        var module = installed.get(moduleName);
        return module != null
                ? module.links()
                : links.computeIfAbsent(
                        moduleName,
                        name -> new ModuleLinks(name, runtime.meter(), runtime.indexForReloadOrRestore(name)));
    }

    /// Returns the links made for the restoring modules, by name.
    Map<String, ModuleLinks> moduleLinks() {
        return links;
    }

    /// Returns the values of the global paths made, by path, not linked.
    Map<String, FunctionValue> pathValues() {
        return pathValues;
    }

    /// Returns the immortal values of the functions of the restoring modules made, by identity, in the order
    /// they were made.
    Map<FunctionIdentity, FunctionValue> constantValues() {
        return constantValues;
    }

    /// Returns the unavailable slots made, in the order they were made.
    public List<UnavailableSlot> unavailableSlots() {
        return List.copyOf(unavailableSlots.values());
    }

    @Override
    public FunctionValue constantValue(FunctionIdentity identity) {
        return constantValues.computeIfAbsent(identity, _ -> {
            var value = links(identity.module()).ownValue(identity);
            linkIfKept(value.slot());
            return value;
        });
    }

    @Override
    public FunctionSlot lambdaSlot(FunctionIdentity identity, CaptureShape shape) {
        var slot = links(identity.module()).lambdaSlot(identity, FunctionConstants.layoutOf(shape));
        linkIfKept(slot);
        return slot;
    }

    @Override
    public FunctionSlot coroutineSlot(FunctionIdentity identity, CaptureShape frame) {
        return links(identity.module()).coroutineSlot(identity, FunctionConstants.layoutOf(frame));
    }

    @Override
    public int moduleIndex(String name) {
        return links(name).moduleIndex();
    }

    @Override
    public CoroutineFrame restoredCoroutine(
            FunctionSlot slot,
            int startingModule,
            int resultInts,
            int resultFloats,
            int resultLongs,
            int resultReferences,
            boolean keepsResult) {
        return runtime.scheduler()
                .restoredCoroutine(
                        slot, startingModule, resultInts, resultFloats, resultLongs, resultReferences, keepsResult);
    }

    @Override
    public CoroutineHandle endedCoroutine(boolean finished) {
        return runtime.scheduler().endedCoroutine(finished);
    }

    /// Links `slot`, if it is a new one of a module a reload keeps, from its module's function table: no unit
    /// will link it, the module's being defined already.
    private void linkIfKept(FunctionSlot slot) {
        var module = installed.get(slot.identity().module());
        if (module != null && !slot.isLinked()) {
            module.links().linkFromTable(slot, module.schema());
        }
    }

    @Override
    public @Nullable FunctionType globalFunctionType(String path) {
        Signature signature;
        if (publications != null) {
            signature = publications.signatureAfter(path);
        } else {
            var definition = runtime.globals().scope().lookup(path);
            signature = definition == null ? null : definition.signature();
        }
        if (signature == null) {
            return null;
        }
        return switch (signature) {
            case Signature.FunctionSignature function ->
                new FunctionType(function.parameterTypes(), function.returnType());
            case Signature.ScriptFunctionSignature function ->
                new FunctionType(function.parameterTypes(), function.returnType());
            default -> null;
        };
    }

    @Override
    public FunctionValue pathValue(String path) {
        var existing = runtime.existingPathValue(path);
        if (existing != null && (publications == null || !publications.changes(path))) {
            return existing;
        }
        return pathValues.computeIfAbsent(
                path,
                _ -> FunctionSlot.unlinked(FunctionIdentity.globalPath(path), CaptureLayout.none())
                        .immortalValue());
    }

    @Override
    public FunctionValue unavailableValue(List<SavedFunction> chain) {
        var description = chain.getFirst();
        var slot = unavailableSlots.get(description);
        if (slot == null) {
            slot = new UnavailableSlot(FunctionSlot.unlinked(description.identity(), CaptureLayout.none()), chain);
            unavailableSlots.put(description, slot);
        }
        return slot.slot().immortalValue();
    }

    @Override
    public ColumnShape shape(String descriptor) {
        return runtime.loadedShape(descriptor);
    }

    @Override
    public Storage emptyStorage(String descriptor) {
        return runtime.loadedEmptyStorage(descriptor);
    }

    @Override
    public boolean isFieldlessEngineStruct(String name) {
        for (var struct : runtime.engineState().javaClasses().structRecords().engineStructs()) {
            if (struct.name().equals(name)) {
                return struct.fields().isEmpty();
            }
        }
        return false;
    }

    @Override
    public List<Type> engineStructTypes() {
        var types = new ArrayList<Type>();
        for (var struct : runtime.engineState().javaClasses().structRecords().engineStructs()) {
            types.add(new StructType(struct));
        }
        return types;
    }

    @Override
    public @Nullable List<Type> eventParameterTypes(String path) {
        var signature = runtime.engineState().definitions().events().lookup(path);
        return signature == null ? null : signature.parameterTypes();
    }

    @Override
    public Subscription subscription(
            String path, FunctionValue handler, String owner, long installation, long sequence) {
        return runtime.events()
                .registry(path)
                .loadedSubscription(handler, owner, links(owner).moduleIndex(), installation, sequence);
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
    /// @param chain the function it is a slot of, then its enclosing functions, innermost first, as a later save
    ///     describes them
    public record UnavailableSlot(FunctionSlot slot, List<SavedFunction> chain) {

        public UnavailableSlot {
            chain = List.copyOf(chain);
        }

        /// Returns the function type of its values.
        public FunctionType type() {
            return chain.getFirst().type();
        }
    }
}
