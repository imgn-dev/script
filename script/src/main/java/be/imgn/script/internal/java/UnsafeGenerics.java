package be.imgn.script.internal.java;

import java.lang.reflect.Executable;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/// The generic types through which erasure would let a script pass a value of the wrong type into the host
/// (milestone 3 design 2.1). Erasure is sound for results but not for inputs: `List.add(E)` erases to
/// `add(Object)`, through which a script could put a `string` into the host's `List<Monster>`, and the host would
/// fail later, in its own code, outside the trap model.
///
/// A parameter's or field's generic type is **unsafe** when it mentions a type variable of a class, is or
/// contains a parameterized type with a type argument other than an unbounded `?` (or a generic array of one),
/// mentions a type variable of a method one of whose bounds is unsafe (followed through the bounds of the type
/// variables it mentions), or, for a parameter, is a type variable of the method itself that also appears in
/// another parameter or in the result. So `<T extends Comparable<T>>` is unsafe, since a script could pass an
/// unrelated `Comparable`, while `<T extends Comparable<?>>` and `<T extends Number>` are safe.
final class UnsafeGenerics {

    private UnsafeGenerics() {}

    /// Returns whether a parameter of `executable` has an unsafe generic type.
    static boolean hasUnsafeParameter(Executable executable) {
        var parameterTypes = genericParameterTypes(executable);
        var methodTypeVariableUses = methodTypeVariableUses(executable, parameterTypes);
        for (var parameterType : parameterTypes) {
            if (isUnsafe(parameterType) || isTiedMethodTypeVariable(parameterType, methodTypeVariableUses)) {
                return true;
            }
        }
        return false;
    }

    /// Returns whether the generic type `type`, of a parameter or field, mentions a type variable of a class or one
    /// with an unsafe bound, or contains a parameterized type with a type argument other than an unbounded `?`.
    static boolean isUnsafe(Type type) {
        return isUnsafe(type, new HashSet<>());
    }

    /// Returns whether `type` is unsafe; `visitedVariables` holds the type variables whose bounds are being checked,
    /// so that a cycle of bounds ends.
    private static boolean isUnsafe(Type type, Set<TypeVariable<?>> visitedVariables) {
        return switch (type) {
            case Class<?> _ -> false;
            case TypeVariable<?> variable ->
                variable.getGenericDeclaration() instanceof Class<?> || hasUnsafeBound(variable, visitedVariables);
            case GenericArrayType array -> isUnsafe(array.getGenericComponentType(), visitedVariables);
            case WildcardType wildcard ->
                anyUnsafe(wildcard.getUpperBounds(), visitedVariables)
                        || anyUnsafe(wildcard.getLowerBounds(), visitedVariables);
            case ParameterizedType parameterized -> isUnsafeParameterization(parameterized, visitedVariables);
            default -> true;
        };
    }

    /// Returns whether a bound of the method type variable `variable` is unsafe, followed through the bounds of the
    /// type variables it mentions: `<T extends List<Monster>>` erases to `List`, the same hole as a parameter
    /// of type `List<Monster>`.
    private static boolean hasUnsafeBound(TypeVariable<?> variable, Set<TypeVariable<?>> visitedVariables) {
        return visitedVariables.add(variable) && anyUnsafe(variable.getBounds(), visitedVariables);
    }

    private static boolean isUnsafeParameterization(
            ParameterizedType parameterized, Set<TypeVariable<?>> visitedVariables) {
        for (var argument : parameterized.getActualTypeArguments()) {
            if (!isUnboundedWildcard(argument)) {
                return true;
            }
        }
        var ownerType = parameterized.getOwnerType();
        return ownerType != null && isUnsafe(ownerType, visitedVariables);
    }

    /// Returns whether `type` is `?`. Reflection cannot tell `? extends Object` from `?`, and both accept the
    /// same values, so both are unbounded here.
    private static boolean isUnboundedWildcard(Type type) {
        return type instanceof WildcardType wildcard
                && wildcard.getLowerBounds().length == 0
                && List.of(wildcard.getUpperBounds()).equals(List.of(Object.class));
    }

    private static boolean anyUnsafe(Type[] types, Set<TypeVariable<?>> visitedVariables) {
        for (var type : types) {
            if (isUnsafe(type, visitedVariables)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isTiedMethodTypeVariable(Type parameterType, List<TypeVariable<?>> methodTypeVariableUses) {
        return parameterType instanceof TypeVariable<?> variable
                && Collections.frequency(methodTypeVariableUses, variable) > 1;
    }

    /// Returns every use of a type variable of `executable` itself in its parameters and result, once per use.
    private static List<TypeVariable<?>> methodTypeVariableUses(Executable executable, List<Type> parameterTypes) {
        var signatureTypes = new ArrayList<>(parameterTypes);
        if (executable instanceof Method method) {
            signatureTypes.add(method.getGenericReturnType());
        }
        var uses = new ArrayList<TypeVariable<?>>();
        for (var type : signatureTypes) {
            collectMethodTypeVariables(type, uses);
        }
        return uses;
    }

    private static void collectMethodTypeVariables(Type type, List<TypeVariable<?>> uses) {
        switch (type) {
            case TypeVariable<?> variable
            when !(variable.getGenericDeclaration() instanceof Class<?>) -> uses.add(variable);
            case GenericArrayType array -> collectMethodTypeVariables(array.getGenericComponentType(), uses);
            case WildcardType wildcard -> {
                collectAll(wildcard.getUpperBounds(), uses);
                collectAll(wildcard.getLowerBounds(), uses);
            }
            case ParameterizedType parameterized -> collectAll(parameterized.getActualTypeArguments(), uses);
            default -> {
                // A class mentions no type variable.
            }
        }
    }

    private static void collectAll(Type[] types, List<TypeVariable<?>> uses) {
        for (var type : types) {
            collectMethodTypeVariables(type, uses);
        }
    }

    /// Returns the generic types of the parameters of `executable`, one per parameter. Reflection leaves out the
    /// implicit parameters, such as the outer instance of an inner class's constructor, when the executable has a
    /// generic signature; those come first, and are given as their erased classes.
    static List<Type> genericParameterTypes(Executable executable) {
        var erasedTypes = executable.getParameterTypes();
        var genericTypes = executable.getGenericParameterTypes();
        var implicitCount = erasedTypes.length - genericTypes.length;
        var types = new ArrayList<Type>();
        for (var index = 0; index < erasedTypes.length; index++) {
            types.add(index < implicitCount ? erasedTypes[index] : genericTypes[index - implicitCount]);
        }
        return types;
    }
}
