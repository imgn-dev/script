package be.imgn.script.internal.runtime;

import be.imgn.script.internal.java.ClassLookup;
import be.imgn.script.internal.java.JavaClasses;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.vm.Signature.FunctionSignature;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.function.Predicate;

/// Turns the host's implementation of a host function into what the VM and the engine store (design 3.3): its script
/// signature, read from the implementation's type, and its implementation adapted to the script semantics of a call,
/// after its call shape is pre-linked.
public final class HostFunctions {

    /// The rule of the mapping of a host function's types, for messages.
    private static final String MAPPED_TYPES = "only int, float, boolean, String, the classes declared on the "
            + "engine, the records declared or mapped as structs and, as a return type, void map to script types";

    private HostFunctions() {}

    /// Returns the script signature of the host function `path` implemented by a handle of type `type`, on an engine
    /// whose classes and records are `classes`: each parameter's type and the return type mapped exactly (design
    /// 1.2), a declared class to its non-null class type (milestone 3 design 1.3), and a record declared or mapped
    /// as a struct to that struct, never an `Option` of it (milestone 4 design 8.2). The signature keeps `type`,
    /// which names the record classes.
    ///
    /// @throws IllegalArgumentException if a parameter or the return type has no script type
    public static FunctionSignature signatureOf(String path, MethodType type, JavaClasses classes) {
        var structRecords = classes.structRecords();
        requireScriptTypes(
                path, type, classes, javaClass -> structRecords.of(javaClass).isPresent());
        var parameterTypes = new ArrayList<Type>();
        for (var parameterClass : type.parameterList()) {
            parameterTypes.add(typeOf(parameterClass, classes));
        }
        return new FunctionSignature(parameterTypes, typeOf(type.returnType(), classes), type);
    }

    /// Returns whether a parameter or the return type of `type` is a record that `isStructRecord` accepts.
    public static boolean namesStructRecord(MethodType type, Predicate<Class<?>> isStructRecord) {
        return type.parameterList().stream().anyMatch(isStructRecord) || isStructRecord.test(type.returnType());
    }

    /// Checks that each parameter type and the return type of `type`, the type of the host function `path`, has a
    /// script type: a built-in type, a class that `classes` finds, or a record that `isStructRecord` accepts.
    ///
    /// @throws IllegalArgumentException if one has none
    public static void requireScriptTypes(
            String path, MethodType type, ClassLookup classes, Predicate<Class<?>> isStructRecord) {
        Predicate<Class<?>> mapped = javaClass -> isStructRecord.test(javaClass)
                || HostTypes.fromClass(javaClass, classes).isPresent();
        for (var index = 0; index < type.parameterCount(); index++) {
            var parameterClass = type.parameterType(index);
            if (!mapped.test(parameterClass)) {
                throw new IllegalArgumentException("host function '" + path + "' cannot take a parameter of the Java "
                        + "type " + parameterClass.getTypeName() + " (parameter " + (index + 1) + "): "
                        + MAPPED_TYPES);
            }
        }
        var returnClass = type.returnType();
        if (!mapped.test(returnClass)) {
            throw new IllegalArgumentException("host function '" + path + "' cannot return the Java type "
                    + returnClass.getTypeName() + ": " + MAPPED_TYPES);
        }
    }

    /// Returns `implementation` adapted to the script semantics of a call, after pre-linking its call shape so that
    /// the first script call of a function of that shape spins no class at the script's depth (design 10.2).
    public static MethodHandle prepare(MethodHandle implementation) {
        HostCallShapes.ensureLinked(implementation.type());
        return HostCallAdapter.adapt(implementation);
    }

    /// Returns the script type of `javaClass`, which has one on the engine of `classes`: the struct of a struct
    /// record, else its type as a host type.
    private static Type typeOf(Class<?> javaClass, JavaClasses classes) {
        var structRecord = classes.structRecords().of(javaClass);
        if (structRecord.isPresent()) {
            return structRecord.get().struct().type();
        }
        return HostTypes.typeOfClass(javaClass, classes).orElseThrow();
    }
}
