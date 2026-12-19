package be.imgn.script.internal.semantics;

import be.imgn.script.internal.java.DeclaredClass;
import be.imgn.script.internal.java.JavaClasses;
import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.layout.Limits;
import be.imgn.script.internal.runtime.HostInterfaces;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/// The host functional interfaces through which a script function crosses to Java (milestone 6 design 5.1): where a
/// value of a declared interface `I` is expected (an argument of a Java method or constructor or of a host function,
/// a value stored in a Java field), a function value of `I`'s **mapped type** is passed, converted to an instance of
/// `I` (design 5.2).
///
/// `I` must be a host interface ([HostInterfaces]: public, not sealed, in an exported package, with exactly one
/// abstract method), and the types of its method must map **exactly** to script types: `int` to `i32`, `long` to `i64`,
/// `float` to `f32`, `boolean` to `bool`, `String` to `string`, a declared class to its non-null type, a record
/// declared or mapped as a struct to that struct, and `void` to no result. A generic interface is seen after erasure,
/// so the method of `Predicate<Monster>` takes an `Object`, which maps only if the engine declares `Object`, which it
/// never can. Its method's parameters take at most [#MAXIMUM_PARAMETER_SLOTS] slots, whose scalars a function value
/// passes in at most [Limits#MAX_FUNCTION_VALUE_PARAMETER_SLOTS] slots. Anything else refuses the interface, with the
/// reason E0292 gives.
public final class CallbackInterfaces {

    /// The reason an interface whose method cannot be implemented is refused.
    public static final String NOT_IMPLEMENTABLE = "it is not a functional interface the host can implement";

    /// The most parameter slots an interface's method may take (plan amendment 105), one per parameter and two for
    /// a `long` or a `double`. Java calls a script function through the interface's adapter,
    /// `(FunctionValue, ReturnRegisters, P...)R`, inside a host entry whose handlers take more slots, with a `null`
    /// check of each reference argument: in the JDK's method handle forms, that chain needs 256 slots for an
    /// interface whose parameters take 244.
    public static final int MAXIMUM_PARAMETER_SLOTS = 243;

    private static final Map<Class<?>, Type> PRIMITIVE_TYPES = Map.of(
            int.class, BuiltinType.I32,
            long.class, BuiltinType.I64,
            float.class, BuiltinType.F32,
            boolean.class, BuiltinType.BOOL,
            void.class, BuiltinType.UNIT);

    private CallbackInterfaces() {}

    /// Returns how a function crosses to Java as the declared class `declaredClass`, on an engine whose classes and
    /// records are `classes`: its mapped type, or why it cannot; `null` if the class is not an interface, where a
    /// function is simply of the wrong type.
    public static @Nullable Mapping mappingOf(DeclaredClass declaredClass, JavaClasses classes) {
        var javaClass = declaredClass.javaClass();
        if (!javaClass.isInterface()) {
            return null;
        }
        var method = functionalMethodOf(javaClass, classes);
        if (method == null) {
            return new Mapping.Refused(NOT_IMPLEMENTABLE);
        }
        var parameterSlots = 0;
        for (var parameterClass : method.getParameterTypes()) {
            parameterSlots += parameterClass == long.class || parameterClass == double.class ? 2 : 1;
        }
        if (parameterSlots > MAXIMUM_PARAMETER_SLOTS) {
            return new Mapping.Refused(String.format(
                    Locale.ROOT,
                    "its method's parameters take %d slots, the limit is %d",
                    parameterSlots,
                    MAXIMUM_PARAMETER_SLOTS));
        }
        return mappingThrough(method, classes);
    }

    /// Returns the one abstract method of `javaClass`, an interface, if it is a host interface on an engine whose
    /// classes are `classes`; else `null`.
    private static @Nullable Method functionalMethodOf(Class<?> javaClass, JavaClasses classes) {
        try {
            return HostInterfaces.functionalMethod(javaClass, classes.lookups());
        } catch (IllegalArgumentException _) {
            return null;
        }
    }

    /// Returns how a function crosses to Java through `method`, the method of a host interface.
    private static Mapping mappingThrough(Method method, JavaClasses classes) {
        var parameterTypes = new ArrayList<Type>();
        for (var parameterClass : method.getParameterTypes()) {
            var type = typeOf(parameterClass, classes);
            if (type == null || type == BuiltinType.UNIT) {
                return new Mapping.Refused(unmapped("takes", parameterClass));
            }
            parameterTypes.add(type);
        }
        var resultType = typeOf(method.getReturnType(), classes);
        if (resultType == null) {
            return new Mapping.Refused(unmapped("returns", method.getReturnType()));
        }
        var type = new FunctionType(parameterTypes, resultType);
        var slots = parameterSlotsOf(type);
        if (slots > Limits.MAX_FUNCTION_VALUE_PARAMETER_SLOTS) {
            return new Mapping.Refused(String.format(
                    Locale.ROOT,
                    "its parameters need %d slots as a function value, the limit is %d",
                    slots,
                    Limits.MAX_FUNCTION_VALUE_PARAMETER_SLOTS));
        }
        return new Mapping.Mapped(method, type);
    }

    /// Returns the parameter slots a call through a value of `type` passes: one per scalar of its parameters, two
    /// for an `i64`.
    private static int parameterSlotsOf(FunctionType type) {
        var slots = 0;
        var layouts = new Layouts();
        for (var parameterType : type.parameterTypes()) {
            slots += layouts.layoutOf(parameterType).slotCount();
        }
        return slots;
    }

    /// Returns the function type that a lambda written where a value of `expected` is expected takes its
    /// parameter types from: the mapped type of a declared interface, nullable or not, that maps; `null` if
    /// `expected` is not such an interface.
    static @Nullable FunctionType expectedFunctionType(@Nullable Type expected, JavaClasses classes) {
        var target = interfaceOf(expected);
        if (target != null && mappingOf(target.declaredClass(), classes) instanceof Mapping.Mapped mapped) {
            return mapped.type();
        }
        return null;
    }

    /// Returns whether a value of `argumentType` is passed as a parameter of type `parameterType` by the conversion
    /// of a function value to a host functional interface whose mapped type it has: for overload resolution.
    static boolean converts(Type argumentType, Type parameterType, JavaClasses classes) {
        var target = interfaceOf(parameterType);
        return argumentType instanceof FunctionType
                && target != null
                && mappingOf(target.declaredClass(), classes) instanceof Mapping.Mapped mapped
                && mapped.type().equals(argumentType);
    }

    /// Returns the declared class type `type` names, nullable or not; `null` for any other type.
    static @Nullable JavaClassType interfaceOf(@Nullable Type type) {
        return type == null
                ? null
                : NullableType.nonNullBase(type) instanceof JavaClassType classType ? classType : null;
    }

    /// Returns the script type of `javaClass` in the exact mapping; `null` if it has none.
    private static @Nullable Type typeOf(Class<?> javaClass, JavaClasses classes) {
        if (javaClass.isPrimitive()) {
            return PRIMITIVE_TYPES.get(javaClass);
        }
        if (javaClass == String.class) {
            return BuiltinType.STRING;
        }
        var structRecord = classes.structRecords().of(javaClass);
        if (structRecord.isPresent()) {
            return structRecord.get().struct().type();
        }
        return classes.declaredClassOf(javaClass).<Type>map(JavaClassType::new).orElse(null);
    }

    /// Returns the reason a method that `verb` (`takes`, `returns`) `javaClass`, which has no script type, is
    /// refused: `its method takes 'long'`, `its method takes 'Object', which the engine does not declare`.
    private static String unmapped(String verb, Class<?> javaClass) {
        var reason = "its method " + verb + " '" + javaClass.getSimpleName() + "'";
        return javaClass.isPrimitive() ? reason : reason + ", which the engine does not declare";
    }

    /// How a function crosses to Java as a declared interface.
    public sealed interface Mapping {

        /// The interface maps: a function value of `type` is passed through `method`.
        ///
        /// @param method the interface's one abstract method
        /// @param type the function type its parameter and result types map to
        record Mapped(Method method, FunctionType type) implements Mapping {}

        /// The interface does not map, for `reason`, which E0292 states.
        ///
        /// @param reason why, such as `its method takes 'long'`
        record Refused(String reason) implements Mapping {}
    }
}
