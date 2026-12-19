package be.imgn.script.internal.runtime;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MutableCallSite;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import org.jspecify.annotations.Nullable;

/// A proxy of an interface over a method handle whose first calls can be made ahead of time, without running the
/// handle (design 5.20): the host's handles, the ticks' entry and the scheduler's resumer.
///
/// A proxy of [InterfaceProxies] calls its handle with `invokeExact` on a handle it holds in a field. The first
/// such call links the invoker of the method's type, and the JDK counts the calls of each handle invoked that way:
/// at the 128th, it **customizes** the handle, compiling a form of its own for it into a new hidden class or two
/// (`java.lang.invoke.MethodHandle.CUSTOMIZE_THRESHOLD`, 127). Both would happen during the game's frames. So the
/// proxy holds the dynamic invoker of a call site of its own, whose target is the handle; [#prepare()] points the
/// call site at an empty handle of the same type, calls the proxy [#DRY_CALLS] times, which links and customizes
/// the proxy's own handle, then points it back at the handle. The empty handle returns zero, `false` or `null` and
/// runs nothing of the VM: no host entry, no script code, no timing or metering. The call site costs a read of its
/// target per call, which the JIT folds once the customized form holds the call site as a constant.
///
/// What the call site's target calls through call sites of its own (a function's, a dispatch's, a snippet's) is
/// customized at its own 128th real call: no dry call reaches it without running it.
///
/// @param <F> the interface's type
final class PreparedProxy<F> {

    /// The calls that customize a handle: the JDK customizes at the call after its count reached the threshold,
    /// whose default and maximum is 127.
    static final int DRY_CALLS = 128;

    private final MutableCallSite callSite;
    private final MethodHandle target;
    private final Method method;
    private final F proxy;
    private boolean prepared;

    private PreparedProxy(Class<F> functionalInterface, Method method, MethodHandle target) {
        this.callSite = new MutableCallSite(target);
        this.target = target;
        this.method = method;
        this.proxy = InterfaceProxies.of(functionalInterface, callSite.dynamicInvoker());
    }

    /// Returns a proxy of the interface `functionalInterface`, whose one abstract method is `method`, over `target`,
    /// a handle of the method's type; not prepared yet.
    static <F> PreparedProxy<F> of(Class<F> functionalInterface, Method method, MethodHandle target) {
        return new PreparedProxy<>(functionalInterface, method, target);
    }

    /// Returns a proxy of `functionalInterface` over `target`, as [#of(Class, Method, MethodHandle)] does, already
    /// prepared.
    static <F> F prepared(Class<F> functionalInterface, Method method, MethodHandle target) {
        var prepared = of(functionalInterface, method, target);
        prepared.prepare();
        return prepared.proxy();
    }

    /// Returns a proxy of `functionalInterface`, an interface its caller checked has one abstract method, over
    /// `target`, already prepared.
    static <F> F prepared(Class<F> functionalInterface, MethodHandle target) {
        for (var method : functionalInterface.getMethods()) {
            if (Modifier.isAbstract(method.getModifiers()) && !isObjectMethod(method)) {
                return prepared(functionalInterface, method, target);
            }
        }
        throw new IllegalArgumentException(functionalInterface.getName() + " has no abstract method");
    }

    /// Returns whether `method` redeclares a public method of [Object], which a proxy does not route to its handle.
    private static boolean isObjectMethod(Method method) {
        try {
            var _ = Object.class.getMethod(method.getName(), method.getParameterTypes());
            return true;
        } catch (NoSuchMethodException exception) {
            return false;
        }
    }

    /// Returns the proxy.
    F proxy() {
        return proxy;
    }

    /// Makes the proxy's first calls, which link and customize what its later calls run, unless it was prepared
    /// already; its target runs at none of them. The calls go through reflection, whose own handle for the method
    /// the JDK customizes once per method of an interface, not once per proxy. A proxy of an interface this module
    /// cannot call reflectively, one of a package its module does not export to this one or one that is not public
    /// (opened through a lookup, design 5.15), stays unprepared.
    void prepare() {
        if (prepared) {
            return;
        }
        var parameters = method.getParameterTypes();
        var arguments = new @Nullable Object[parameters.length];
        for (var index = 0; index < parameters.length; index++) {
            arguments[index] = zeroOf(parameters[index]);
        }
        callSite.setTarget(MethodHandles.empty(target.type()));
        try {
            for (var dry = 0; dry < DRY_CALLS; dry++) {
                var _ = method.invoke(proxy, arguments);
            }
        } catch (IllegalAccessException exception) {
            // The real calls do not need this access: the proxy's own class makes them.
        } catch (InvocationTargetException exception) {
            throw new IllegalStateException("the empty target of a proxy threw", exception.getCause());
        } finally {
            callSite.setTarget(target);
        }
        prepared = true;
    }

    /// Returns the zero of `type` as reflection passes it: boxed for a primitive, `null` for a reference.
    private static @Nullable Object zeroOf(Class<?> type) {
        if (!type.isPrimitive()) {
            return null;
        }
        return switch (type.getName()) {
            case "boolean" -> false;
            case "char" -> '\0';
            case "byte" -> (byte) 0;
            case "short" -> (short) 0;
            case "int" -> 0;
            case "long" -> 0L;
            case "float" -> 0.0f;
            default -> 0.0;
        };
    }
}
