package be.imgn.script.internal.runtime;

import be.imgn.script.internal.codegen.ModuleClassEmitter;
import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.layout.ScalarKind;
import be.imgn.script.internal.runtime.support.ReturnRegisters;
import be.imgn.script.internal.semantics.FunctionType;
import be.imgn.script.internal.vm.ModuleStateSchema;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandleProxies;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/// Runs the initialiser of one module variable, `$init$name`, through a host entry, and stores its value in the
/// variable's cells (milestone 7 design 2.2, 10.1 phase 3): what a restore does for a variable new to the state,
/// or one a resolution reset, instead of running the module initialiser, which would run every other statement
/// again. The method returns a scalar value as its result, and a compound one as its first scalar with the others
/// in the return registers (milestone 4 design 7.4); the value is owned, and moves into the cells, as the module
/// initialiser moves it.
final class VariableInitializers {

    private VariableInitializers() {}

    /// Runs the initialiser of `variable`, of the installed module `module`, and stores the value.
    ///
    /// @throws be.imgn.script.ScriptTrap if the initialiser traps
    static void run(InstalledModule module, ModuleStateSchema.Variable variable, HostEntryState entryState) {
        var method = initializerOf(module, variable);
        Supplier<?> initializer = MethodHandleProxies.asInterfaceInstance(
                Supplier.class,
                HostEntry.wrap(
                        method.asType(MethodType.methodType(Object.class)),
                        entryState,
                        EntryPoint.initializer(module.name())));
        var first = initializer.get();
        var scalars = scalarsOf(variable, first, entryState.registers());
        var cells = new ArrayList<>();
        variable.cellNames().forEach(cellName -> cells.add(module.links().cell(cellName)));
        RestoredCells.write(cells, scalars);
    }

    private static MethodHandle initializerOf(InstalledModule module, ModuleStateSchema.Variable variable) {
        var lookup = FunctionConstants.moduleLookup(module.loader(), module.name());
        var name = ScriptStacks.VARIABLE_INITIALIZER_PREFIX + variable.name();
        var descriptor = ModuleClassEmitter.methodTypeOf(new FunctionType(List.of(), variable.type()));
        try {
            return lookup.findStatic(lookup.lookupClass(), name, descriptor.resolveConstantDesc(lookup));
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("the initialiser '" + name + "' cannot be found", exception);
        }
    }

    /// Returns the scalars of the value whose first scalar is `first` and whose others the registers hold:
    /// register `k` of a kind holds the `k`-th scalar of that kind after the first.
    private static @Nullable Object[] scalarsOf(
            ModuleStateSchema.Variable variable, @Nullable Object first, ReturnRegisters registers) {
        var layout = new Layouts().layoutOf(variable.type());
        var scalars = new Object[layout.scalarCount()];
        if (scalars.length == 0) {
            return scalars;
        }
        scalars[0] = first;
        var nextRegisters = new EnumMap<ScalarKind, Integer>(ScalarKind.class);
        for (var index = 1; index < scalars.length; index++) {
            var kind = layout.scalars().get(index).kind();
            var register = nextRegisters.getOrDefault(kind, 0);
            nextRegisters.put(kind, register + 1);
            scalars[index] = switch (kind) {
                case INT -> registers.getInt(register);
                case FLOAT -> registers.getFloat(register);
                case LONG -> registers.getLong(register);
                case REFERENCE -> registers.takeReference(register);
            };
        }
        return scalars;
    }
}
