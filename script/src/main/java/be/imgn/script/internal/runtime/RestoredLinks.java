package be.imgn.script.internal.runtime;

import be.imgn.script.internal.codegen.ModuleClassEmitter;
import be.imgn.script.internal.runtime.VmRuntime.RestoredModule;
import be.imgn.script.internal.vm.ModuleStateSchema;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.List;
import java.util.Objects;

/// Links the function slots a restore made before the modules were installed (milestone 7 design 10.1 phase 2,
/// B5): the VM's value of each global path the state holds, to the path's call site; each unavailable slot, to a
/// target that traps with `function unavailable` naming its module; and checks that the installation linked
/// each lambda slot, which a value of the state shares with the code that creates the lambda's values.
final class RestoredLinks {

    private RestoredLinks() {}

    /// Links the slots `slots` made, once the modules `restored` are installed and their paths published.
    ///
    /// @throws IllegalStateException if a lambda slot is not linked, or an unavailable slot's type cannot be
    ///     resolved, which a restore that matched the state to the modules never causes
    static void link(VmRuntime runtime, RestoreSlots slots, List<RestoredModule> restored) {
        for (var entry : slots.pathValues().entrySet()) {
            var path = entry.getKey();
            var type = Objects.requireNonNull(slots.globalFunctionType(path), "the type of a restored path");
            runtime.linkRestoredPathValue(path, entry.getValue(), type);
        }
        linkUnavailable(runtime, slots, restored);
        linkFromTables(slots, restored);
        for (var links : slots.moduleLinks().values()) {
            for (var slot : links.lambdaSlots().values()) {
                if (!slot.isLinked()) {
                    throw new IllegalStateException(
                            "no installed lambda links the restored slot of " + slot.displayText());
                }
            }
        }
    }

    /// Links the value of each function the state holds that the code of its module never takes as a value, so
    /// that its module's linkage left it unlinked (design 7.3).
    private static void linkFromTables(RestoreSlots slots, List<RestoredModule> restored) {
        for (var value : slots.constantValues().values()) {
            var slot = value.slot();
            if (!slot.isLinked()) {
                var moduleName = slot.identity().module();
                slots.links(moduleName).linkFromTable(slot, schemaOf(restored, moduleName));
            }
        }
    }

    private static ModuleStateSchema schemaOf(List<RestoredModule> restored, String moduleName) {
        for (var module : restored) {
            if (module.module().name().equals(moduleName)) {
                return Objects.requireNonNull(module.compiled().stateSchema(), "stateSchema");
            }
        }
        throw new IllegalStateException("no restored module named '" + moduleName + "'");
    }

    private static void linkUnavailable(VmRuntime runtime, RestoreSlots slots, List<RestoredModule> restored) {
        var unavailable = slots.unavailableSlots();
        if (unavailable.isEmpty()) {
            return;
        }
        if (restored.isEmpty()) {
            throw new IllegalStateException("unavailable values restored without any module");
        }
        // The class loader of any module's unit sees the classes of every type a value of the state can have.
        var first = restored.getFirst().module();
        var lookup = FunctionConstants.moduleLookup(first.loader(), first.name());
        for (var slot : unavailable) {
            var function = slot.slot();
            function.linkUnavailable(resolve(lookup, slot), function.identity().module());
            slot.chain().forEach(runtime::keepRestoredUnavailable);
        }
    }

    private static MethodType resolve(MethodHandles.Lookup lookup, RestoreSlots.UnavailableSlot slot) {
        try {
            return ModuleClassEmitter.valueCallTypeOf(slot.type()).resolveConstantDesc(lookup);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException(
                    "the type of the unavailable slot of " + slot.slot().displayText() + " cannot be resolved",
                    exception);
        }
    }
}
