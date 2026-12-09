package be.imgn.script.internal.java;

import java.lang.reflect.GenericArrayType;
import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/// Whether a method overrides one of a generic supertype whose erased parameter types differ from its own, as
/// `handle(Hero)` of a class implementing `Handler<Hero>` overrides `handle(T)`, erased to `handle(Object)`. javac
/// then adds a bridge `handle(Object)` that calls `handle(Hero)`; reflection does not say which method a bridge
/// calls, so this follows the Java rule instead: the supertype's parameter types, with the type arguments that the
/// class seen through gives the supertype substituted, erase to the overriding method's parameter types.
final class GenericOverrides {

    private GenericOverrides() {}

    /// Returns whether `method` overrides `overridden` in the class `through`, a subtype of both their classes,
    /// once the type arguments `through` gives the class of `overridden` are substituted: same name, and the same
    /// erased parameter types after substitution. `method` may be inherited from a class that is not generic, as
    /// `handle(Hero)` of a class `C extends Base implements Handler<Hero>` where `Base` declares it. Static methods
    /// override nothing.
    static boolean overrides(Class<?> through, Method method, Method overridden) {
        var candidate = method.getDeclaringClass() != overridden.getDeclaringClass()
                && method.getDeclaringClass().isAssignableFrom(through)
                && overridden.getDeclaringClass().isAssignableFrom(through)
                && method.getName().equals(overridden.getName())
                && !DeclarationRules.isStatic(method)
                && !DeclarationRules.isStatic(overridden);
        if (!candidate) {
            return false;
        }
        var genericParameterTypes = overridden.getGenericParameterTypes();
        var parameterTypes = method.getParameterTypes();
        if (genericParameterTypes.length != parameterTypes.length) {
            return false;
        }
        var typeArguments = typeArgumentsOf(through);
        for (var index = 0; index < parameterTypes.length; index++) {
            if (erasure(genericParameterTypes[index], typeArguments) != parameterTypes[index]) {
                return false;
            }
        }
        return true;
    }

    /// Returns the methods that `bridge`, a bridge javac added to its class, calls: the methods of that class,
    /// inherited or not and not bridges, that override in it a method of a supertype with the bridge's name and
    /// erased parameter types.
    static List<Method> targetsOf(Method bridge) {
        var owner = bridge.getDeclaringClass();
        var bridged = new ArrayList<Method>();
        for (var supertype : supertypesOf(owner)) {
            for (var method : supertype.getDeclaredMethods()) {
                var sameErasure = method.getName().equals(bridge.getName())
                        && Arrays.equals(method.getParameterTypes(), bridge.getParameterTypes());
                if (sameErasure && !method.isBridge()) {
                    bridged.add(method);
                }
            }
        }
        var targets = new ArrayList<Method>();
        for (var candidate : owner.getMethods()) {
            if (!candidate.isBridge() && bridged.stream().anyMatch(method -> overrides(owner, candidate, method))) {
                targets.add(candidate);
            }
        }
        return targets;
    }

    /// Returns the proper supertypes of `type`, classes and interfaces, each once.
    private static Set<Class<?>> supertypesOf(Class<?> type) {
        var supertypes = new LinkedHashSet<Class<?>>();
        var pending = new ArrayDeque<Class<?>>();
        pending.add(type);
        while (!pending.isEmpty()) {
            var current = pending.remove();
            var direct = new ArrayList<>(List.of(current.getInterfaces()));
            if (current.getSuperclass() != null) {
                direct.add(current.getSuperclass());
            }
            for (var supertype : direct) {
                if (supertypes.add(supertype)) {
                    pending.add(supertype);
                }
            }
        }
        return supertypes;
    }

    /// Returns the type arguments that `type` gives its supertypes, directly or not, by type variable. A value may
    /// itself be a type variable of `type` or of a class between, which [#erasure(Type, Map)] follows.
    private static Map<TypeVariable<?>, Type> typeArgumentsOf(Class<?> type) {
        var typeArguments = new HashMap<TypeVariable<?>, Type>();
        collectTypeArguments(type, typeArguments);
        return typeArguments;
    }

    private static void collectTypeArguments(Class<?> type, Map<TypeVariable<?>, Type> typeArguments) {
        var genericSupertypes = new ArrayList<Type>();
        if (type.getGenericSuperclass() != null) {
            genericSupertypes.add(type.getGenericSuperclass());
        }
        genericSupertypes.addAll(List.of(type.getGenericInterfaces()));
        for (var genericSupertype : genericSupertypes) {
            if (genericSupertype instanceof ParameterizedType parameterized
                    && parameterized.getRawType() instanceof Class<?> rawType) {
                var typeParameters = rawType.getTypeParameters();
                var actualArguments = parameterized.getActualTypeArguments();
                for (var index = 0; index < typeParameters.length; index++) {
                    typeArguments.put(typeParameters[index], actualArguments[index]);
                }
                collectTypeArguments(rawType, typeArguments);
            } else if (genericSupertype instanceof Class<?> plainSupertype) {
                collectTypeArguments(plainSupertype, typeArguments);
            }
        }
    }

    /// Returns the erasure of `type` once the type variables in `typeArguments` are replaced by their arguments.
    /// A type variable without an argument erases to its first bound.
    private static Class<?> erasure(Type type, Map<TypeVariable<?>, Type> typeArguments) {
        return switch (type) {
            case Class<?> plainClass -> plainClass;
            case ParameterizedType parameterized -> erasure(parameterized.getRawType(), typeArguments);
            case GenericArrayType array ->
                erasure(array.getGenericComponentType(), typeArguments).arrayType();
            case TypeVariable<?> variable -> {
                var argument = typeArguments.get(variable);
                yield erasure(argument != null ? argument : variable.getBounds()[0], typeArguments);
            }
            case WildcardType wildcard -> erasure(wildcard.getUpperBounds()[0], typeArguments);
            default -> Object.class;
        };
    }
}
