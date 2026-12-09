package be.imgn.script;

import static java.util.Objects.requireNonNull;

import be.imgn.script.internal.runtime.HostFunctions;
import be.imgn.script.internal.runtime.HostInterfaces;
import be.imgn.script.internal.runtime.HostTypes;
import be.imgn.script.internal.syntax.ModifiedUtf8;
import be.imgn.script.internal.vm.GlobalPaths;
import be.imgn.script.internal.vm.Signature.FunctionSignature;
import java.lang.invoke.MethodHandle;

/// The argument checks of the global definitions a host makes, on a [Vm] or on an [Engine.Builder]: they follow the
/// same rules (milestone 2 design 1.3), and fail before anything changes.
final class DefinitionChecks {

    private DefinitionChecks() {}

    /// Checks the arguments of a variable or constant: a valid path, a type that holds values, and a value of that
    /// type.
    ///
    /// @param valueParameter the name of the value's parameter, for a `null` value
    /// @param valueDescription how messages name the value, such as `the initial value of 'gold'`
    static void checkValueDefinition(
            String name, ScriptType type, Object value, String valueParameter, String valueDescription) {
        requireNonNull(name, "name");
        requireNonNull(type, "type");
        requireNonNull(value, valueParameter);
        GlobalPaths.validate(name);
        if (type == ScriptType.VOID) {
            throw new IllegalArgumentException("'" + name + "' cannot be of type 'void', which has no value");
        }
        HostTypes.requireValueOf(type, value, valueDescription);
    }

    /// Checks the arguments of a constant: those of any value definition, and a string short enough for a class
    /// file's constant.
    static void checkConstant(String name, ScriptType type, Object value) {
        checkValueDefinition(name, type, value, "value", "the value of '" + name + "'");
        if (value instanceof String string && ModifiedUtf8.length(string) > ModifiedUtf8.MAXIMUM_CONSTANT_BYTES) {
            throw new IllegalArgumentException("the value of constant '" + name + "' is too long: "
                    + ModifiedUtf8.length(string) + " bytes, the limit is " + ModifiedUtf8.MAXIMUM_CONSTANT_BYTES);
        }
    }

    /// Checks the arguments of a host function implemented by a method handle, and returns its script signature.
    static FunctionSignature functionSignature(String name, MethodHandle implementation) {
        requireNonNull(name, "name");
        requireNonNull(implementation, "implementation");
        GlobalPaths.validate(name);
        return HostFunctions.signatureOf(name, implementation.type());
    }

    /// Checks the arguments of a host function implemented by an instance of a host interface, and returns a handle
    /// on the interface's method bound to the instance.
    static MethodHandle boundImplementation(String name, Class<?> functionalInterface, Object implementation) {
        requireNonNull(name, "name");
        requireNonNull(functionalInterface, "functionalInterface");
        requireNonNull(implementation, "implementation");
        GlobalPaths.validate(name);
        return HostInterfaces.boundMethod(functionalInterface, implementation);
    }
}
