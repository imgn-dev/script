package be.imgn.script.internal.runtime;

import be.imgn.script.internal.java.GenericOverrides;
import be.imgn.script.internal.java.HostLookups;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/// The rules for host functional interfaces (design 1.2): the interfaces through which the host passes a function to
/// the VM, and through which it calls script code.
///
/// A host interface is an interface that is not sealed, with exactly one abstract method in the sense of JLS 9.8:
/// abstract methods that match a public method of [Object], such as a redeclared `equals`, do not count. It is
/// public, in a package its module exports to everyone (every package of an unnamed module is), or opened to scripts
/// by a lookup given to the engine builder (design 5.15). The engine reaches the method of a public one with
/// [MethodHandles#publicLookup()] through the interface itself ([#handleOf]), which needs exactly these access
/// conditions: the interface the method is inherited from, if any, need not be public; it reaches that of another
/// through the lookup that opened it.
public final class HostInterfaces {

    private HostInterfaces() {}

    /// Returns the one abstract method of the host interface `functionalInterface`, which one of `lookups` opens to
    /// scripts if it is not public ([#isPublic(Class)]).
    ///
    /// @throws IllegalArgumentException if `functionalInterface` is not a host interface, saying why
    public static Method functionalMethod(Class<?> functionalInterface, List<MethodHandles.Lookup> lookups) {
        if (!functionalInterface.isInterface()) {
            throw notAHostInterface(functionalInterface, "it is not an interface");
        }
        if (!isPublic(functionalInterface) && HostLookups.find(lookups, functionalInterface) == null) {
            var reason = Modifier.isPublic(functionalInterface.getModifiers())
                    ? "its module " + functionalInterface.getModule().getName() + " does not export its package "
                            + functionalInterface.getPackageName() + " to everyone"
                    : "it is not public";
            throw notAHostInterface(functionalInterface, reason + HostLookups.noLookupReason(lookups));
        }
        if (functionalInterface.isSealed()) {
            throw notAHostInterface(functionalInterface, "it is sealed");
        }
        var abstractMethods = abstractMethodsOf(functionalInterface);
        if (abstractMethods.size() != 1) {
            throw notAHostInterface(
                    functionalInterface, "it has " + abstractMethods.size() + " abstract methods, not exactly one");
        }
        return abstractMethods.getFirst();
    }

    /// Returns the generic types of the parameters of `method`, the method of the host interface
    /// `functionalInterface`, as the interface sees them: with the type arguments it gives the interface that
    /// declares the method substituted (`Hero` for the parameter of `accept` through `interface OnHit extends
    /// Consumer<Hero>`). A type variable the interface does not bind stays, and reads as its bound, as through a
    /// raw interface.
    public static List<Type> parameterTypes(Class<?> functionalInterface, Method method) {
        return Arrays.stream(method.getGenericParameterTypes())
                .map(type -> GenericOverrides.substituted(type, functionalInterface))
                .toList();
    }

    /// Returns the generic result type of `method`, the method of the host interface `functionalInterface`, as the
    /// interface sees it, as [#parameterTypes(Class, Method)] does: `String` for `get` through `interface Naming
    /// extends Supplier<String>`.
    public static Type returnType(Class<?> functionalInterface, Method method) {
        return GenericOverrides.substituted(method.getGenericReturnType(), functionalInterface);
    }

    /// Returns whether `functionalInterface` is public, in a package its module exports to everyone: the engine
    /// reaches it without a lookup, and makes its proxies with [java.lang.invoke.MethodHandleProxies].
    public static boolean isPublic(Class<?> functionalInterface) {
        return Modifier.isPublic(functionalInterface.getModifiers())
                && functionalInterface.getModule().isExported(functionalInterface.getPackageName());
    }

    /// Returns a handle on the method of the host interface `functionalInterface`, which one of `lookups` opens if
    /// it is not public, bound to `implementation`.
    ///
    /// @throws IllegalArgumentException if `functionalInterface` is not a host interface, or `implementation` does
    ///     not implement it
    public static MethodHandle boundMethod(
            Class<?> functionalInterface, Object implementation, List<MethodHandles.Lookup> lookups) {
        var method = functionalMethod(functionalInterface, lookups);
        if (!functionalInterface.isInstance(implementation)) {
            throw new IllegalArgumentException("the implementation, "
                    + implementation.getClass().getName() + ", does not implement " + functionalInterface.getName());
        }
        return handleOf(functionalInterface, method).bindTo(implementation);
    }

    /// Returns a handle on `method`, the method of the host interface `functionalInterface`, which takes the
    /// receiver first. The handle is found through `functionalInterface`, not through the interface that
    /// declares `method`: a public interface may inherit its method from one that is not public, whose public
    /// members are accessible through the public one only (JLS 6.6.1), as in the Java code
    /// `publicInterface.method(…)`. It is found with the public lookup, or for an interface that is not public,
    /// with the lookup that opened it ([HostLookups#lookupOf(Class)]).
    ///
    /// @throws IllegalArgumentException if the lookup cannot reach the method through the interface
    public static MethodHandle handleOf(Class<?> functionalInterface, Method method) {
        var type = MethodType.methodType(method.getReturnType(), method.getParameterTypes());
        var opened = isPublic(functionalInterface) ? null : HostLookups.lookupOf(functionalInterface);
        var lookup = opened == null ? MethodHandles.publicLookup() : opened;
        try {
            return lookup.findVirtual(functionalInterface, method.getName(), type);
        } catch (NoSuchMethodException | IllegalAccessException exception) {
            throw new IllegalArgumentException(
                    "cannot use " + functionalInterface.getName() + " as a host interface: its method is not "
                            + "accessible",
                    exception);
        }
    }

    /// Returns the abstract methods of `functionalInterface`, its own and inherited, that do not match a public
    /// method of [Object], each signature once.
    static List<Method> abstractMethodsOf(Class<?> functionalInterface) {
        var methods = new ArrayList<Method>();
        for (var method : functionalInterface.getMethods()) {
            var counts = Modifier.isAbstract(method.getModifiers())
                    && !isPublicObjectMethod(method)
                    && methods.stream().noneMatch(other -> sameSignature(other, method));
            if (counts) {
                methods.add(method);
            }
        }
        return methods;
    }

    private static boolean isPublicObjectMethod(Method method) {
        return Arrays.stream(Object.class.getMethods()).anyMatch(objectMethod -> sameSignature(objectMethod, method));
    }

    private static boolean sameSignature(Method first, Method second) {
        return first.getName().equals(second.getName())
                && Arrays.equals(first.getParameterTypes(), second.getParameterTypes());
    }

    private static IllegalArgumentException notAHostInterface(Class<?> type, String reason) {
        return new IllegalArgumentException("cannot use " + type.getName() + " as a host interface: " + reason);
    }
}
