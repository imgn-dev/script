package be.imgn.script.internal.runtime;

import be.imgn.script.internal.codegen.ModuleClassEmitter;
import be.imgn.script.internal.compiler.LinkageRequest;
import be.imgn.script.internal.runtime.support.CaptureLayout;
import be.imgn.script.internal.runtime.support.FunctionSlot;
import be.imgn.script.internal.runtime.support.FunctionValue;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.util.List;

/// The installation constants of a module's named functions (milestone 6 design 2.1, 2.2, F3): for each
/// function a unit takes as a value, one slot per installation, keyed by the function's identity, its module
/// and name, and the slot's immortal value, which is the unit's linkage entry.
///
/// A slot is created with the unit's linkage, before the unit's class exists, and linked once the unit is
/// defined, before any of its code runs: its target is the function's method with the `FunctionValue` parameter
/// dropped (`MethodHandles.dropArguments`), looked up through the module class, so that a call through the
/// value runs the method itself, which writes the return registers as a direct call does (design 2.3).
final class FunctionConstants {

    private FunctionConstants() {}

    /// Returns the immortal value of the function `request` names in the module `moduleName`, whose slot is not
    /// linked yet.
    static FunctionValue create(String moduleName, LinkageRequest.FunctionConstant request) {
        var identity = FunctionIdentity.function(moduleName, request.functionName());
        return FunctionSlot.unlinked(identity, CaptureLayout.none()).immortalValue();
    }

    /// Links the slot of each function constant among `requests`, whose resolved entries `linkageTable` holds,
    /// to the function's method in the module class `loader` defines for the module `moduleName`.
    ///
    /// @throws IllegalStateException if a function's method cannot be found, which a unit the compiler
    ///     generated never causes
    static void link(
            ScriptClassLoader loader, String moduleName, List<LinkageRequest> requests, List<Object> linkageTable) {
        MethodHandles.Lookup lookup = null;
        for (var index = 0; index < requests.size(); index++) {
            if (requests.get(index) instanceof LinkageRequest.FunctionConstant request) {
                if (lookup == null) {
                    lookup = moduleLookup(loader, moduleName);
                }
                var value = (FunctionValue) linkageTable.get(index);
                value.slot().link(targetOf(lookup, request));
            }
        }
    }

    /// Returns a lookup with private access to the module class, whose methods are private unless exported.
    private static MethodHandles.Lookup moduleLookup(ScriptClassLoader loader, String moduleName) {
        try {
            var moduleClass = loader.loadClass(ModuleClassEmitter.classNameOf(moduleName));
            return MethodHandles.privateLookupIn(moduleClass, MethodHandles.lookup());
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("generated module class is not loadable: " + moduleName, exception);
        }
    }

    /// Returns the target of the slot of the function `request`: its method, which takes a first parameter, the
    /// function value, that it ignores.
    private static MethodHandle targetOf(MethodHandles.Lookup lookup, LinkageRequest.FunctionConstant request) {
        try {
            var type = request.descriptor().resolveConstantDesc(lookup);
            var method = lookup.findStatic(lookup.lookupClass(), request.methodName(), type);
            return MethodHandles.dropArguments(method, 0, FunctionValue.class);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException(
                    "the method of function '" + request.functionName() + "' cannot be found", exception);
        }
    }
}
