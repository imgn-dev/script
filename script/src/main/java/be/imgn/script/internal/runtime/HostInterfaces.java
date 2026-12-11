package be.imgn.script.internal.runtime;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/// The rules for host functional interfaces (design 1.2): the interfaces through which the host passes a function to
/// the VM, and through which it calls script code.
///
/// A host interface is a public interface that is not sealed, in a package its module exports to everyone (every
/// package of an unnamed module is), with exactly one abstract method in the sense of JLS 9.8: abstract methods that
/// match a public method of [Object], such as a redeclared `equals`, do not count. The engine reaches the method with
/// [MethodHandles#publicLookup()] through the interface itself ([#handleOf]), which needs exactly these access
/// conditions: the interface the method is inherited from, if any, need not be public.
public final class HostInterfaces {

    private HostInterfaces() {}

    /// Returns the one abstract method of the host interface `functionalInterface`.
    ///
    /// @throws IllegalArgumentException if `functionalInterface` is not a host interface, saying why
    public static Method functionalMethod(Class<?> functionalInterface) {
        if (!functionalInterface.isInterface()) {
            throw notAHostInterface(functionalInterface, "it is not an interface");
        }
        if (!Modifier.isPublic(functionalInterface.getModifiers())) {
            throw notAHostInterface(functionalInterface, "it is not public");
        }
        if (functionalInterface.isSealed()) {
            throw notAHostInterface(functionalInterface, "it is sealed");
        }
        if (!functionalInterface.getModule().isExported(functionalInterface.getPackageName())) {
            throw notAHostInterface(
                    functionalInterface,
                    "its module " + functionalInterface.getModule().getName() + " does not export its package "
                            + functionalInterface.getPackageName() + " to everyone");
        }
        var abstractMethods = abstractMethodsOf(functionalInterface);
        if (abstractMethods.size() != 1) {
            throw notAHostInterface(
                    functionalInterface, "it has " + abstractMethods.size() + " abstract methods, not exactly one");
        }
        return abstractMethods.getFirst();
    }

    /// Returns a handle on the method of the host interface `functionalInterface`, bound to `implementation`.
    ///
    /// @throws IllegalArgumentException if `functionalInterface` is not a host interface, or `implementation` does
    ///     not implement it
    public static MethodHandle boundMethod(Class<?> functionalInterface, Object implementation) {
        var method = functionalMethod(functionalInterface);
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
    /// `publicInterface.method(…)`.
    ///
    /// @throws IllegalArgumentException if the public lookup cannot reach the method through the interface
    public static MethodHandle handleOf(Class<?> functionalInterface, Method method) {
        var type = MethodType.methodType(method.getReturnType(), method.getParameterTypes());
        try {
            return MethodHandles.publicLookup().findVirtual(functionalInterface, method.getName(), type);
        } catch (NoSuchMethodException | IllegalAccessException exception) {
            throw new IllegalArgumentException(
                    "cannot use " + functionalInterface.getName() + " as a host interface: its method is not "
                            + "accessible",
                    exception);
        }
    }

    /// Returns the abstract methods of `functionalInterface`, its own and inherited, that do not match a public
    /// method of [Object], each signature once.
    private static List<Method> abstractMethodsOf(Class<?> functionalInterface) {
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
