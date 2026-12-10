package be.imgn.script;

import static java.util.Objects.requireNonNull;

import be.imgn.script.internal.java.ClassLookup;
import be.imgn.script.internal.java.JavaClasses;
import be.imgn.script.internal.runtime.HostFunctions;
import be.imgn.script.internal.runtime.HostInterfaces;
import be.imgn.script.internal.runtime.HostTypes;
import be.imgn.script.internal.semantics.StructType;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.syntax.ModifiedUtf8;
import be.imgn.script.internal.vm.GlobalPaths;
import be.imgn.script.internal.vm.Signature.FunctionSignature;
import java.lang.invoke.MethodHandle;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;

/// The argument checks of the global definitions a host makes, on a [Vm] or on an [Engine.Builder]: they follow the
/// same rules (milestone 2 design 1.3), and fail before anything changes.
final class DefinitionChecks {

    private DefinitionChecks() {}

    /// Checks the arguments of a variable, on an engine whose classes and records are `classes`: a valid path, a
    /// type that holds values and whose class, if any, is declared, and a value of that type (milestone 3 design
    /// 1.3). Returns the compiler's type of the variable.
    static Type checkVariable(String name, ScriptType type, @Nullable Object initialValue, JavaClasses classes) {
        requireNonNull(name, "name");
        requireNonNull(type, "type");
        GlobalPaths.validate(name);
        requireNotVoid(name, type);
        var variableType = HostTypes.toType(type, classes);
        if (variableType instanceof StructType) {
            throw new IllegalArgumentException("variable '" + name + "' cannot be of type '" + type.name()
                    + "': global variables of struct types are not supported yet");
        }
        HostTypes.requireValue(variableType, initialValue, "initialValue", "the initial value of '" + name + "'");
        return variableType;
    }

    /// Checks the arguments of a constant: a valid path, a built-in type that holds values (a constant is folded
    /// into the code that uses it, which an object cannot be), a value of that type, and a string short enough
    /// for a class file's constant.
    static void checkConstant(String name, ScriptType type, Object value) {
        requireNonNull(name, "name");
        requireNonNull(type, "type");
        requireNonNull(value, "value");
        GlobalPaths.validate(name);
        requireNotVoid(name, type);
        if (type.isNullable() || type.javaClass() != null) {
            throw new IllegalArgumentException("constant '" + name + "' cannot be of type '" + type.name()
                    + "': a constant is of type i32, f32, bool or string");
        }
        HostTypes.requireValueOf(type, value, "the value of '" + name + "'");
        if (value instanceof String string && ModifiedUtf8.length(string) > ModifiedUtf8.MAXIMUM_CONSTANT_BYTES) {
            throw new IllegalArgumentException("the value of constant '" + name + "' is too long: "
                    + ModifiedUtf8.length(string) + " bytes, the limit is " + ModifiedUtf8.MAXIMUM_CONSTANT_BYTES);
        }
    }

    /// Checks the arguments of a host function implemented by a method handle, on an engine whose classes and
    /// records are `classes`, and returns its script signature.
    static FunctionSignature functionSignature(String name, MethodHandle implementation, JavaClasses classes) {
        checkFunction(name, implementation);
        return HostFunctions.signatureOf(name, implementation.type(), classes);
    }

    /// Checks the arguments of a host function implemented by a method handle, on an engine builder whose classes
    /// `classes` finds and that declares or maps the records `isStructRecord` accepts: each type of the handle must
    /// have a script type.
    static void checkFunction(
            String name, MethodHandle implementation, ClassLookup classes, Predicate<Class<?>> isStructRecord) {
        checkFunction(name, implementation);
        HostFunctions.requireScriptTypes(name, implementation.type(), classes, isStructRecord);
    }

    private static void checkFunction(String name, MethodHandle implementation) {
        requireNonNull(name, "name");
        requireNonNull(implementation, "implementation");
        GlobalPaths.validate(name);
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

    private static void requireNotVoid(String name, ScriptType type) {
        if (type.equals(ScriptType.VOID)) {
            throw new IllegalArgumentException("'" + name + "' cannot be of type 'void', which has no value");
        }
    }
}
