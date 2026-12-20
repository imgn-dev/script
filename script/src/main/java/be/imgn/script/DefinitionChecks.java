package be.imgn.script;

import static java.util.Objects.requireNonNull;

import be.imgn.script.internal.java.ClassLookup;
import be.imgn.script.internal.java.JavaClasses;
import be.imgn.script.internal.runtime.HostFunctions;
import be.imgn.script.internal.runtime.HostInterfaces;
import be.imgn.script.internal.runtime.HostTypes;
import be.imgn.script.internal.semantics.StructType;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.syntax.Lexer;
import be.imgn.script.internal.syntax.ModifiedUtf8;
import be.imgn.script.internal.vm.GlobalPaths;
import be.imgn.script.internal.vm.Signature.FunctionSignature;
import be.imgn.script.internal.vm.Signature.VariableSignature;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.util.List;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;

/// The argument checks of the global definitions a host makes, on a [Vm] or on an [Engine.Builder]: they follow the
/// same rules (milestone 2 design 1.3), and fail before anything changes.
final class DefinitionChecks {

    private DefinitionChecks() {}

    /// Checks the arguments of a variable, on an engine whose classes and records are `classes`: a valid path, a
    /// type that holds values and whose class, if any, is declared, or a record declared or mapped as a struct, and
    /// a value of that type: for a struct, an instance of exactly the token's record (milestone 3 design 1.3,
    /// milestone 4 design 8.3). Returns the signature of the variable.
    static VariableSignature checkVariable(
            String name, ScriptType type, boolean readOnly, @Nullable Object initialValue, JavaClasses classes) {
        requireNonNull(name, "name");
        requireNonNull(type, "type");
        GlobalPaths.validate(name);
        requireNotVoid(name, type);
        var variableType = HostTypes.toType(type, classes);
        var signature = new VariableSignature(variableType, readOnly, recordOf(type, variableType));
        HostTypes.requireValue(
                variableType, signature.record(), initialValue, "initialValue", "the initial value of '" + name + "'");
        return signature;
    }

    /// Returns the record class of the token `type`, of the compiler's type `variableType`, if that is a struct:
    /// the token's own class, which need not be its struct's primary record.
    private static @Nullable Class<? extends Record> recordOf(ScriptType type, Type variableType) {
        if (!(variableType instanceof StructType)) {
            return null;
        }
        var javaClass = requireNonNull(type.javaClass(), "the class of a struct token");
        return javaClass.asSubclass(Record.class);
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
                    + "': a constant is of type i32, i64, f32, bool or string");
        }
        HostTypes.requireValueOf(type, value, "the value of '" + name + "'");
        if (value instanceof String string && ModifiedUtf8.length(string) > ModifiedUtf8.MAXIMUM_CONSTANT_BYTES) {
            throw new IllegalArgumentException("the value of constant '" + name + "' is too long: "
                    + ModifiedUtf8.length(string) + " bytes, the limit is " + ModifiedUtf8.MAXIMUM_CONSTANT_BYTES);
        }
    }

    /// Checks the arguments of a host function implemented by a method handle whose parameters have the Java
    /// types `parameters`, on an engine whose classes and records are `classes`, and returns its script signature.
    static FunctionSignature functionSignature(
            String name, MethodHandle implementation, List<java.lang.reflect.Type> parameters, JavaClasses classes) {
        checkNameAndImplementation(name, implementation);
        return HostFunctions.signatureOf(name, implementation.type(), parameters, classes);
    }

    /// Checks the arguments of a host function implemented by a method handle whose parameters have the Java
    /// types `parameters`, on an engine builder whose classes `classes` finds and that declares or maps the
    /// records `isStructRecord` accepts: each type of the handle must have a script type.
    static void checkFunction(
            String name,
            MethodHandle implementation,
            List<java.lang.reflect.Type> parameters,
            ClassLookup classes,
            Predicate<Class<?>> isStructRecord) {
        checkNameAndImplementation(name, implementation);
        HostFunctions.requireScriptTypes(name, implementation.type(), parameters, classes, isStructRecord);
    }

    private static void checkNameAndImplementation(String name, MethodHandle implementation) {
        requireNonNull(name, "name");
        requireNonNull(implementation, "implementation");
        GlobalPaths.validate(name);
    }

    /// Checks the arguments of a host function implemented by an instance of a host interface, and returns a handle
    /// on the interface's method bound to the instance; an interface that is not public must be opened by one of
    /// `lookups` (design 5.15).
    static MethodHandle boundImplementation(
            String name, Class<?> functionalInterface, Object implementation, List<MethodHandles.Lookup> lookups) {
        requireNonNull(name, "name");
        requireNonNull(functionalInterface, "functionalInterface");
        requireNonNull(implementation, "implementation");
        GlobalPaths.validate(name);
        return HostInterfaces.boundMethod(functionalInterface, implementation, lookups);
    }

    private static void requireNotVoid(String name, ScriptType type) {
        if (type.equals(ScriptType.VOID)) {
            throw new IllegalArgumentException("'" + name + "' cannot be of type 'void', which has no value");
        }
    }

    /// The parameters of a host function's implementation: their Java types, generic for a host interface's method
    /// so that a `List` parameter names its element type, and their names if they are known.
    ///
    /// @param types the Java types of the parameters
    /// @param names the names of the parameters, `null` if they are not known
    record HostParameters(
            List<java.lang.reflect.Type> types, @Nullable List<String> names) {

        /// Returns the parameters of the method of `functionalInterface`, a host interface, opened by one of
        /// `lookups` if it is not public, with their names if it was compiled with `-parameters`.
        static HostParameters of(Class<?> functionalInterface, List<MethodHandles.Lookup> lookups) {
            var method = HostInterfaces.functionalMethod(functionalInterface, lookups);
            return new HostParameters(
                    List.of(method.getGenericParameterTypes()), DefinitionListing.parameterNamesOf(method));
        }

        /// Returns the parameters of `implementation`: their classes, without names.
        static HostParameters of(MethodHandle implementation) {
            return new HostParameters(List.copyOf(implementation.type().parameterList()), null);
        }

        /// Returns the parameters of `implementation`, the implementation of the host function `name`, named
        /// `names`.
        ///
        /// @throws IllegalArgumentException if `names` does not name each parameter once, with an
        ///     identifier that is not a keyword
        static HostParameters of(String name, MethodHandle implementation, List<String> names) {
            var count = implementation.type().parameterCount();
            if (names.size() != count) {
                throw new IllegalArgumentException("function '" + name + "' has " + count + " parameters, but "
                        + names.size() + " parameter names are given");
            }
            for (var index = 0; index < count; index++) {
                var parameterName = requireNonNull(names.get(index), "parameterNames element");
                if (!Lexer.isIdentifier(parameterName) || Lexer.isKeyword(parameterName)) {
                    throw new IllegalArgumentException("'" + parameterName + "' cannot name a parameter of function '"
                            + name + "': it must be an identifier that is not a keyword");
                }
                if (names.subList(0, index).contains(parameterName)) {
                    throw new IllegalArgumentException(
                            "function '" + name + "' has two parameters named '" + parameterName + "'");
                }
            }
            return new HostParameters(List.copyOf(implementation.type().parameterList()), names);
        }
    }
}
