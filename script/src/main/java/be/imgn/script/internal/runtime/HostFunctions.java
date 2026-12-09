package be.imgn.script.internal.runtime;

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

    /// Returns the script signature of the host function `path` implemented by a handle of type `type`: each
    /// parameter's type and the return type mapped exactly (design 1.2).
    ///
    /// @throws IllegalArgumentException if a parameter or the return type has no script type
    public static FunctionSignature signatureOf(String path, MethodType type) {
        var parameterTypes = new ArrayList<Type>();
        for (var index = 0; index < type.parameterCount(); index++) {
            var parameterClass = type.parameterType(index);
            if (!HostTypes.hasScriptType(parameterClass)) {
                throw new IllegalArgumentException("host function '" + path + "' cannot take a parameter of the Java "
                        + "type " + parameterClass.getTypeName() + " (parameter " + (index + 1) + "): "
                        + HostTypes.MAPPED_TYPES);
            }
            parameterTypes.add(HostTypes.toType(HostTypes.fromClass(parameterClass)));
        }
        var returnClass = type.returnType();
        if (!HostTypes.hasScriptType(returnClass)) {
            throw new IllegalArgumentException("host function '" + path + "' cannot return the Java type "
                    + returnClass.getTypeName() + ": " + HostTypes.MAPPED_TYPES);
        }
        return new FunctionSignature(parameterTypes, HostTypes.toType(HostTypes.fromClass(returnClass)));
    }

    /// Returns `implementation` adapted to the script semantics of a call, after pre-linking its call shape so that
    /// the first script call of a function of that shape spins no class at the script's depth (design 10.2).
    public static MethodHandle prepare(MethodHandle implementation) {
        HostCallShapes.ensureLinked(implementation.type());
        return HostCallAdapter.adapt(implementation);
    }
}
