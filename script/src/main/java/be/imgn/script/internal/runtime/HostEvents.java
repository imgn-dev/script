package be.imgn.script.internal.runtime;

import be.imgn.script.ScriptType;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.java.ClassLookup;
import be.imgn.script.internal.java.JavaClasses;
import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.vm.EventSignature;
import be.imgn.script.internal.vm.Signature.FunctionSignature;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/// The checks and signatures of the events an engine declares (milestone 6 design 9.1): their parameter types
/// are those of a host function's parameters, none nullable, and their parameter slots fit every call that
/// passes them.
public final class HostEvents {

    /// The most parameter slots an event may have, each parameter taking one per scalar, two for
    /// an `i64`, and at least one: the
    /// JVM allows 255 in a method handle's call, the handle included, and a host's raise, a host entry, has an
    /// exception handler that takes the throwable and the pin stack's depth before the arguments (plan
    /// amendment 93). The dispatcher's `invokeExact` of a handler takes the function value before them, one
    /// slot less.
    public static final int MAXIMUM_SLOTS = 252;

    private static final String PARAMETER_RULE = "an event's parameters are of the types i32, i64, f32, bool and "
            + "string, of the classes declared on the engine, and of the records declared or mapped as structs, none "
            + "nullable";

    private HostEvents() {}

    /// Checks the parameter types of the event `path`, on an engine builder whose classes `classes` finds and
    /// that declares or maps the records `isStructRecord` accepts.
    ///
    /// @throws IllegalArgumentException if one is nullable, `void`, or the type of a class neither declared nor
    ///     a record declared or mapped as a struct
    public static void checkDeclaredTypes(
            String path, List<ScriptType> parameterTypes, ClassLookup classes, Predicate<Class<?>> isStructRecord) {
        for (var index = 0; index < parameterTypes.size(); index++) {
            var type = parameterTypes.get(index);
            var javaClass = ApiAccess.factory().javaClassOf(type);
            var accepted = !type.isNullable()
                    && !type.equals(ScriptType.VOID)
                    && (javaClass == null
                            || isStructRecord.test(javaClass)
                            || classes.declaredClassOf(javaClass).isPresent());
            if (!accepted) {
                throw new IllegalArgumentException("event '" + path + "' cannot have a parameter of type '"
                        + type.name() + "' (parameter " + (index + 1) + "): " + PARAMETER_RULE);
            }
        }
    }

    /// Returns the signature of the event `path` whose parameters are of `parameterTypes`, checked already, on
    /// an engine whose classes and records are `classes`.
    ///
    /// @throws IllegalArgumentException if the parameters need more than [#MAXIMUM_SLOTS] slots
    public static EventSignature signatureOf(String path, List<ScriptType> parameterTypes, JavaClasses classes) {
        var types = new ArrayList<Type>();
        var javaTypes = new ArrayList<Class<?>>();
        var layouts = new Layouts();
        var slots = 0;
        for (var parameterType : parameterTypes) {
            var type = HostTypes.toType(parameterType, classes);
            types.add(type);
            var javaClass = ApiAccess.factory().javaClassOf(parameterType);
            javaTypes.add(javaClass != null ? javaClass : HostTypes.toClass(parameterType));
            slots += Math.max(1, layouts.layoutOf(type).slotCount());
        }
        if (slots > MAXIMUM_SLOTS) {
            throw new IllegalArgumentException(
                    "event '" + path + "' needs " + slots + " parameter slots, the limit is " + MAXIMUM_SLOTS);
        }
        var methodType = MethodType.methodType(void.class, javaTypes);
        return new EventSignature(path, new FunctionSignature(types, BuiltinType.UNIT, methodType));
    }
}
