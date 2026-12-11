package be.imgn.script.internal.runtime.support;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandleProxies;

/// The converter of one VM through which generated code passes a function value to Java where a host functional
/// interface is expected (milestone 6 design 5.2): a linkage entry, one per VM for each interface its code converts
/// to. Generated code calls [#toJava(FunctionValue)], then casts the result to the interface.
///
/// The converter holds the interface and the VM's **entry**, a method handle of type `(FunctionValue, P...)R`: a
/// host entry into the VM, around the `null` checks of the interface method's reference parameters, around the
/// engine's adapter method for the interface, which reads the components of record arguments, calls through the
/// value and builds the result's record. Each conversion binds the entry to the frozen value and makes the proxy
/// of the interface over it.
public final class JavaAdapter {

    private final Class<?> functionalInterface;
    private final MethodHandle entry;

    /// Creates the converter to `functionalInterface`, whose proxies call `entry`, of type `(FunctionValue, P...)R`
    /// where `(P...)R` is the type of the interface's method.
    public JavaAdapter(Class<?> functionalInterface, MethodHandle entry) {
        this.functionalInterface = functionalInterface;
        this.entry = entry;
    }

    /// Returns the interface the converter converts to.
    public Class<?> functionalInterface() {
        return functionalInterface;
    }

    /// Returns an instance of the interface that calls `value` (design 5.2): a proxy over the entry bound to the
    /// frozen value ([Freezing]). The proxy of an installation's immortal value is cached in its slot, so that the
    /// same named function or capture-free lambda passed again gives the same object; any other conversion makes a
    /// new proxy.
    ///
    /// @throws AssertionError if the value, or a function value it reaches, was released, or, under the borrow
    ///     checker, popped from the arena
    public Object toJava(FunctionValue value) {
        value.requireUsable();
        var frozen = Freezing.freeze(value);
        var slot = frozen.slot();
        if (!slot.isInstallationConstant(frozen)) {
            return proxyOf(frozen);
        }
        var cached = slot.cachedProxy(functionalInterface);
        if (cached != null) {
            return cached;
        }
        var proxy = proxyOf(frozen);
        slot.cacheProxy(functionalInterface, proxy);
        return proxy;
    }

    private Object proxyOf(FunctionValue frozen) {
        RuntimeHooks.reach(RuntimeHooks.ALLOCATION);
        return MethodHandleProxies.asInterfaceInstance(functionalInterface, entry.bindTo(frozen));
    }
}
