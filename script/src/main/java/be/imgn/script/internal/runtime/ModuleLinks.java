package be.imgn.script.internal.runtime;

import be.imgn.script.internal.compiler.LinkageRequest;
import be.imgn.script.internal.runtime.support.CaptureLayout;
import be.imgn.script.internal.runtime.support.FunctionSlot;
import be.imgn.script.internal.runtime.support.FunctionValue;
import be.imgn.script.internal.runtime.support.Meter;
import be.imgn.script.internal.vm.ModuleStateSchema;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MutableCallSite;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;

/// What the units of one installation of a module, and the modules that import it, link of it (milestone 6 design
/// 2.1, 6.6): the cells of its module variables, by name; the immortal values of its named functions and of its
/// lambdas that capture nothing, one per function per installation, by identity; and the **script call site**
/// of each exported function, method and operator another module calls or takes as a value, by method name, a
/// [MutableCallSite] of the method's type whose target is the method itself, never wrapped, so that it writes
/// the return registers as a direct call does; and the slots of its lambdas that capture, by identity.
///
/// The cells and the values of the module's own linkage are recorded as the module's unit is linked; those that
/// another module asks for, once the module is installed, are created then, and linked at once. A restore asks
/// for values and lambda slots before the unit is linked (milestone 7 design 10.1), which its linkage then
/// shares. Every map is looked up only, never iterated, but the lambda slots, which a restore checks in the order
/// it made them.
final class ModuleLinks {

    private final String moduleName;
    private final Map<String, Object> cells = new HashMap<>();
    private final Map<FunctionIdentity, FunctionValue> values = new HashMap<>();
    private final Map<String, MutableCallSite> callSites = new HashMap<>();
    private final Map<FunctionIdentity, FunctionSlot> lambdaSlots = new LinkedHashMap<>();

    /// The resume slots of the module's coroutine functions (milestone 10 design 4.1), in the order the linkage
    /// made them.
    private final Map<FunctionIdentity, FunctionSlot> coroutineSlots = new LinkedHashMap<>();

    /// The VM's meter, which the lambda slots take (milestone 8 design AL6); `null` in an unmetered VM.
    private final @Nullable Meter meter;

    /// The index of the module in the VM (milestone 8 design ED1), which the slots of its functions carry;
    /// [ModuleIndex#NONE] for a snippet's links.
    private final int moduleIndex;

    /// The class loader of the module's unit, set once the unit is defined.
    private @Nullable ScriptClassLoader loader;

    /// A lookup with private access to the module class, made the first time a method is looked up.
    private MethodHandles.@Nullable Lookup lookup;

    /// Creates the links of an installation of the module `moduleName`, whose index in the VM is `moduleIndex`,
    /// whose unit is not defined yet, in a VM metered by `meter`, `null` if it is unmetered.
    ModuleLinks(String moduleName, @Nullable Meter meter, int moduleIndex) {
        this.moduleName = moduleName;
        this.meter = meter;
        this.moduleIndex = moduleIndex;
    }

    /// Returns the index of the module in the VM (milestone 8 design ED1).
    int moduleIndex() {
        return moduleIndex;
    }

    String moduleName() {
        return moduleName;
    }

    /// Records `cell`, the cell of the module variable, or of the scalar of one, named `name`.
    void addCell(String name, Object cell) {
        cells.put(name, cell);
    }

    /// Returns whether the installation has a cell named `name`; for tests.
    boolean hasCell(String name) {
        return cells.containsKey(name);
    }

    /// Returns the number of cells of the installation; for tests.
    int cellCount() {
        return cells.size();
    }

    /// Returns the cell of the module variable, or of the scalar of one, named `name`, which the module exports.
    ///
    /// @throws IllegalStateException if the module has no such cell, which a unit compiled against its interface
    ///     never asks for
    Object cell(String name) {
        var cell = cells.get(name);
        if (cell == null) {
            throw new IllegalStateException("module '" + moduleName + "' has no variable '" + name + "'");
        }
        return cell;
    }

    /// Returns the immortal value of the function `identity` of the module, creating its slot, not linked, the
    /// first time: the module's own linkage asks for it before its unit is defined.
    FunctionValue ownValue(FunctionIdentity identity) {
        return values.computeIfAbsent(
                identity,
                _ -> FunctionSlot.unlinked(identity, CaptureLayout.none(), null, moduleIndex)
                        .immortalValue());
    }

    /// Returns the slot of the lambda `identity` of the module, whose values have captures laid out as `layout`,
    /// creating it, not linked, the first time: a restore asks for it before the module's linkage does
    /// (milestone 7 design 10.1), so that the values it built and those the code makes share one slot.
    ///
    /// @throws IllegalStateException if the slot exists with another layout, which a restore that matched the
    ///     lambda's captures never causes
    FunctionSlot lambdaSlot(FunctionIdentity identity, CaptureLayout layout) {
        var slot =
                lambdaSlots.computeIfAbsent(identity, _ -> FunctionSlot.unlinked(identity, layout, meter, moduleIndex));
        if (!slot.layout().sameAs(layout)) {
            throw new IllegalStateException("the slot of " + identity.displayText() + " has another capture layout");
        }
        return slot;
    }

    /// Returns the resume slot `identity` of a coroutine function of the module whose frames have the layout
    /// `layout` (milestone 10 design 4.1), made the first time it is asked for.
    FunctionSlot coroutineSlot(FunctionIdentity identity, CaptureLayout layout) {
        return coroutineSlots.computeIfAbsent(
                identity, _ -> FunctionSlot.unlinked(identity, layout, meter, moduleIndex));
    }

    /// Returns the slots of the module's lambdas made so far, by identity; looked up only.
    Map<FunctionIdentity, FunctionSlot> lambdaSlots() {
        return lambdaSlots;
    }

    /// Records `unitLoader`, the class loader of the module's unit once it is defined, through whose module
    /// class the script call sites and the slots of this installation find their methods.
    void define(ScriptClassLoader unitLoader) {
        this.loader = unitLoader;
    }

    /// Returns the target of the slot of `request`, the module's own function or lambda constant: a function's
    /// method with the `FunctionValue` parameter dropped, through its script call site if it is exported, so
    /// that a reload retargets one place; a lambda's method as it is; or a coroutine function's resume method
    /// with the `FunctionValue` parameter dropped.
    SlotTarget targetOf(LinkageRequest request) {
        return switch (request) {
            case LinkageRequest.FunctionConstant function ->
                function.exported()
                        ? SlotTarget.through(callSite(function.methodName(), function.descriptor()))
                        : SlotTarget.ignoringValue(method(function.methodName(), function.descriptor()));
            case LinkageRequest.LambdaConstant lambda ->
                SlotTarget.direct(method(lambda.methodName(), lambda.descriptor()));
            case LinkageRequest.DeclaredHandler handler ->
                SlotTarget.ignoringValue(method(handler.methodName(), handler.descriptor()));
            case LinkageRequest.FunctionSlotEntry slot ->
                SlotTarget.direct(method(slot.methodName(), slot.descriptor()));
            case LinkageRequest.CoroutineSlot slot ->
                SlotTarget.ignoringValue(method(slot.methodName(), slot.descriptor()));
            default -> throw new IllegalArgumentException("not the request of a function slot: " + request);
        };
    }

    /// Links `slot`, the slot of a value of the module's function or lambda without captures that a restore
    /// made, if the module's own linkage did not: its code never takes the function as a value (milestone 7
    /// design 7.3). The method is the one `schema`, the module's state schema, names for it, reached as
    /// [#targetOf(LinkageRequest)] reaches a constant's.
    ///
    /// @throws IllegalStateException if `schema` has no such function with a value form, which a restore that
    ///     matched the state to the module never causes
    void linkFromTable(FunctionSlot slot, ModuleStateSchema schema) {
        var identity = slot.identity();
        var target = tableTarget(identity, schema);
        if (target != null) {
            target.link(slot);
            return;
        }
        throw new IllegalStateException(
                "module '" + moduleName + "' has no function " + identity.displayText() + " with a value form");
    }

    /// Returns the cell named `name` if the installation has one, else `null`: a reload's new installation has
    /// the cells it keeps of the one it replaces before its linkage is resolved (milestone 7 design 11.2).
    @Nullable
    Object existingCell(String name) {
        return cells.get(name);
    }

    /// Returns the script call sites made, by method name; looked up and walked only by a reload.
    Map<String, MutableCallSite> callSites() {
        return callSites;
    }

    /// Returns the script call sites made, in method-name order.
    List<MutableCallSite> sortedCallSites() {
        var sites = new ArrayList<MutableCallSite>();
        for (var methodName : new TreeSet<>(callSites.keySet())) {
            sites.add(callSites.get(methodName));
        }
        return sites;
    }

    /// Returns the slots of the module's own functions and lambdas made so far: those of the values made, then
    /// the lambda slots, then the resume slots of its coroutine functions, each group in no particular order,
    /// which no use depends on.
    List<FunctionSlot> ownSlots() {
        var slots = new ArrayList<FunctionSlot>();
        values.values().forEach(value -> slots.add(value.slot()));
        slots.addAll(lambdaSlots.values());
        slots.addAll(coroutineSlots.values());
        return slots;
    }

    /// Returns the immortal value of the function `identity` of this installation if one was made, else `null`.
    @Nullable
    FunctionValue existingValue(FunctionIdentity identity) {
        return values.get(identity);
    }

    /// Makes `callSite`, the script call site a reload keeps of the installation it replaces (milestone 7 design
    /// 11.2), this installation's call site of the method `methodName`, before its linkage is resolved; the reload
    /// retargets it to the method once it switches.
    void adoptCallSite(String methodName, MutableCallSite callSite) {
        callSites.put(methodName, callSite);
    }

    /// Returns the target a slot of the function `identity` of the module, which `schema`, its state schema,
    /// describes, calls it through: a named function's method with the `FunctionValue` parameter dropped,
    /// through its script call site if it is exported; or a lambda's value method as it is; `null` if the
    /// schema has no such function with a value form.
    @Nullable
    SlotTarget tableTarget(FunctionIdentity identity, ModuleStateSchema schema) {
        for (var function : schema.functions()) {
            if (function.identity().equals(identity)) {
                var method = function.method();
                return function.exported()
                        ? SlotTarget.through(callSite(method.name(), method.descriptor()))
                        : SlotTarget.ignoringValue(method(method.name(), method.descriptor()));
            }
        }
        for (var lambda : schema.lambdas()) {
            var method = lambda.valueMethod();
            if (lambda.identity().equals(identity) && method != null) {
                return SlotTarget.direct(method(method.name(), method.descriptor()));
            }
        }
        return null;
    }

    /// Returns the method `method` of the module class.
    MethodHandle methodOf(ModuleStateSchema.MethodRef method) {
        return method(method.name(), method.descriptor());
    }

    /// Returns the immortal value that `request`, a function or lambda constant of a unit of another module,
    /// names of this installation: the one the module's own linkage made, or a new one, linked at once.
    FunctionValue importedValue(LinkageRequest request) {
        var identity = identityOf(request);
        var value = values.get(identity);
        if (value == null) {
            value = ownValue(identity);
            targetOf(request).link(value.slot());
        }
        return value;
    }

    /// Returns the script call site of the method `methodName` of type `descriptor`, created the first time.
    MutableCallSite callSite(String methodName, MethodTypeDesc descriptor) {
        var callSite = callSites.get(methodName);
        if (callSite == null) {
            // At the host's depth, so that no first call through it initialises a class deep in a recursion.
            HostCallShapes.ensureScriptCallLinked(descriptor);
            callSite = new MutableCallSite(method(methodName, descriptor));
            callSites.put(methodName, callSite);
        }
        return callSite;
    }

    /// Returns the identity of the function `request`, a function or lambda constant, names.
    static FunctionIdentity identityOf(LinkageRequest request) {
        return switch (request) {
            case LinkageRequest.FunctionConstant function ->
                FunctionIdentity.function(function.module(), function.functionName());
            case LinkageRequest.LambdaConstant lambda -> lambda.identity();
            case LinkageRequest.DeclaredHandler handler -> handler.identity();
            default -> throw new IllegalArgumentException("not the request of a constant function: " + request);
        };
    }

    private MethodHandles.Lookup lookup() {
        var moduleLookup = lookup;
        if (moduleLookup == null) {
            var unitLoader = loader;
            if (unitLoader == null) {
                throw new IllegalStateException("the unit of module '" + moduleName + "' is not defined yet");
            }
            moduleLookup = FunctionConstants.moduleLookup(unitLoader, moduleName);
            lookup = moduleLookup;
        }
        return moduleLookup;
    }

    private MethodHandle method(String methodName, MethodTypeDesc descriptor) {
        var moduleLookup = lookup();
        try {
            var type = descriptor.resolveConstantDesc(moduleLookup);
            return moduleLookup.findStatic(moduleLookup.lookupClass(), methodName, type);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("the method '" + methodName + "' cannot be found", exception);
        }
    }
}
