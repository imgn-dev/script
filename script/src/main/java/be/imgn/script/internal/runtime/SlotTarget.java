package be.imgn.script.internal.runtime;

import be.imgn.script.internal.runtime.support.FunctionSlot;
import be.imgn.script.internal.runtime.support.FunctionValue;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.MutableCallSite;

/// The target of a function slot of a module's function, of type `(FunctionValue, P...)R`, with its **callee**:
/// what the target calls, a method of the module class or the script call site of an exported function. A
/// named function's or a declared handler's method does not take the function value, so its target wraps the
/// method or the call site's invoker; the slot keeps the callee beside the target so that the checks of tests
/// see which module class a slot runs after a reload (milestone 7 design 11.2). Each factory builds the target
/// from the callee, so the two always agree.
///
/// @param target the slot's target
/// @param callee what `target` calls: a direct method handle of the module class or a [MutableCallSite]
record SlotTarget(MethodHandle target, Object callee) {

    /// Returns the target of a lambda's slot: `method`, which takes the function value first, as it is.
    static SlotTarget direct(MethodHandle method) {
        return new SlotTarget(method, method);
    }

    /// Returns the target that calls `method`, of type `(P...)R`, with the function value dropped.
    static SlotTarget ignoringValue(MethodHandle method) {
        return new SlotTarget(MethodHandles.dropArguments(method, 0, FunctionValue.class), method);
    }

    /// Returns the target that calls through `callSite`, the script call site of an exported function, with the
    /// function value dropped, so that a reload retargets one place.
    static SlotTarget through(MutableCallSite callSite) {
        return new SlotTarget(MethodHandles.dropArguments(callSite.dynamicInvoker(), 0, FunctionValue.class), callSite);
    }

    MethodType type() {
        return target.type();
    }

    /// Links `slot`, which is not linked yet, to this target.
    void link(FunctionSlot slot) {
        slot.link(target, callee);
    }

    /// Makes `slot`, which a reload keeps, the slot of `identity`, whose calls invoke this target (S8).
    void rebind(FunctionSlot slot, FunctionIdentity identity) {
        slot.rebind(identity, target, callee);
    }
}
