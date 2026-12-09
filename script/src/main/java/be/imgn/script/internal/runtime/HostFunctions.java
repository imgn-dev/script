package be.imgn.script.internal.runtime;

import be.imgn.script.internal.java.ClassLookup;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.vm.Signature.FunctionSignature;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodType;
import java.util.ArrayList;

/// Turns the host's implementation of a host function into what the VM and the engine store (design 3.3): its script
/// signature, read from the implementation's type, and its implementation adapted to the script semantics of a call,
/// after its call shape is pre-linked.
public final class HostFunctions {

    private HostFunctions() {}

    /// Returns the script signature of the host function `path` implemented by a handle of type `type`, on an engine
    /// whose classes `classes` finds: each parameter's type and the return type mapped exactly (design 1.2), a
    /// declared class to its non-null class type (milestone 3 design 1.3).
    ///
    /// @throws IllegalArgumentException if a parameter or the return type has no script type
    public static FunctionSignature signatureOf(String path, MethodType type, ClassLookup classes) {
        var parameterTypes = new ArrayList<Type>();
        for (var index = 0; index < type.parameterCount(); index++) {
            var parameterClass = type.parameterType(index);
            var parameterNumber = index + 1;
            var parameterType = HostTypes.typeOfClass(parameterClass, classes)
                    .orElseThrow(() -> new IllegalArgumentException("host function '" + path + "' cannot take a "
                            + "parameter of the Java type " + parameterClass.getTypeName() + " (parameter "
                            + parameterNumber + "): " + HostTypes.MAPPED_TYPES));
            parameterTypes.add(parameterType);
        }
        var returnClass = type.returnType();
        var returnType = HostTypes.typeOfClass(returnClass, classes)
                .orElseThrow(() -> new IllegalArgumentException("host function '" + path + "' cannot return the Java "
                        + "type " + returnClass.getTypeName() + ": " + HostTypes.MAPPED_TYPES));
        return new FunctionSignature(parameterTypes, returnType);
    }

    /// Returns `implementation` adapted to the script semantics of a call, after pre-linking its call shape so that
    /// the first script call of a function of that shape spins no class at the script's depth (design 10.2).
    public static MethodHandle prepare(MethodHandle implementation) {
        HostCallShapes.ensureLinked(implementation.type());
        return HostCallAdapter.adapt(implementation);
    }
}
