package be.imgn.script.internal.runtime.support;

import be.imgn.script.ScriptTrap;
import be.imgn.script.internal.runtime.FunctionIdentity;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import org.jspecify.annotations.Nullable;

/// The VM-owned slot of one function identity in one installation of its module (milestone 6 design 2.1): its
/// identity, the layout of its values' captures, and its **target**, a method handle of exactly the type
/// `(FunctionValue, P...)R` that a call through any of its values invokes. Every function value refers to
/// generated code only through its slot.
///
/// Generated code creates the values of a lambda that captures with [#newValue()] on a slot loaded as a linkage
/// entry, and the arena's scoped values from a slot too ([PinStack#pushScoped(FunctionSlot)]). The
/// installation's immortal value of a function without captures, [#immortalValue()], is a linkage constant.
///
/// Under the borrow checker, a scoped value popped from the arena is given a **poison slot** (design F11 rule
/// 8): a slot of the same identity and layout whose target throws an [AssertionError] naming the function and
/// the line where the value was popped.
///
/// The slot also caches the Java proxy of its immortal value, for one interface (design 5.2), and a failed
/// installation **retires** its slots (design 2.5): their target then traps with `function unavailable`.
public final class FunctionSlot {

    /// The function the slot is of; a reload that keeps the slot gives it the identity of the function it binds to
    /// (milestone 7 design 11.2, S8).
    private FunctionIdentity identity;

    private final CaptureLayout layout;
    /// The method handle a call invokes; `null` until the slot of a named function is linked, once its unit is
    /// defined.
    private @Nullable MethodHandle target;

    /// What the target calls, for the checks of tests, which see through the target's wrapper which module
    /// class a slot runs after a reload: the target itself, or the module's method or script call site whose
    /// invoker it calls with the function value dropped; `null` until the slot is linked, and once it is
    /// retired.
    private @Nullable Object callee;

    /// Where the value given this poison slot was popped; `null` for a slot that is not a poison slot.
    private final @Nullable Throwable poppedAt;

    /// The installation's immortal value, created by the first [#immortalValue()].
    private @Nullable FunctionValue immortalValue;

    /// The target of this slot's poison slots, created by the first pop under the borrow checker.
    private @Nullable MethodHandle poisonTarget;

    /// The functional interface of [#cachedProxy], `null` until the installation's immortal value is first passed
    /// to Java (milestone 6 design 5.2).
    private @Nullable Class<?> proxyInterface;

    /// The proxy of the installation's immortal value for [#proxyInterface], kept so that passing the same named
    /// function or capture-free lambda to Java again gives the same object.
    private @Nullable Object cachedProxy;

    /// Whether the slot was retired: its target traps with `function unavailable`.
    private boolean retired;

    /// Creates the slot of the function `identity`, whose values have captures of `layout` and whose calls
    /// invoke `target`.
    ///
    /// @throws IllegalArgumentException if `target`'s first parameter is not a [FunctionValue]
    public FunctionSlot(FunctionIdentity identity, CaptureLayout layout, MethodHandle target) {
        requireTakesValueFirst(target);
        this(identity, layout, target, null);
    }

    private FunctionSlot(
            FunctionIdentity identity,
            CaptureLayout layout,
            @Nullable MethodHandle target,
            @Nullable Throwable poppedAt) {
        this.identity = identity;
        this.layout = layout;
        this.target = target;
        this.callee = target;
        this.poppedAt = poppedAt;
    }

    /// Returns the slot of the function `identity`, whose values have captures of `layout`, before its target
    /// exists: the slot of a named function is created with its unit's linkage, before the unit defines the
    /// function's method, and is linked ([#link(MethodHandle)]) once it does, before any of the unit's code
    /// runs.
    public static FunctionSlot unlinked(FunctionIdentity identity, CaptureLayout layout) {
        return new FunctionSlot(identity, layout, null, null);
    }

    /// Links an [unlinked][#unlinked] slot to its target.
    ///
    /// @throws IllegalStateException if the slot is linked already
    /// @throws IllegalArgumentException if `target`'s first parameter is not a [FunctionValue]
    public void link(MethodHandle target) {
        link(target, target);
    }

    /// Links an [unlinked][#unlinked] slot to its target, which calls `callee`: a method handle or a script
    /// call site of the slot's module (see [#callee()]). For the runtime.
    ///
    /// @throws IllegalStateException if the slot is linked already
    /// @throws IllegalArgumentException if `target`'s first parameter is not a [FunctionValue]
    public void link(MethodHandle target, Object callee) {
        if (this.target != null) {
            throw new IllegalStateException("the slot is linked already: ".concat(displayText()));
        }
        requireTakesValueFirst(target);
        this.target = target;
        this.callee = callee;
    }

    private static void requireTakesValueFirst(MethodHandle target) {
        var type = target.type();
        if (type.parameterCount() == 0 || type.parameterType(0) != FunctionValue.class) {
            throw new IllegalArgumentException(
                    "the target of a function slot must take the function value first: ".concat(type.toString()));
        }
    }

    public FunctionIdentity identity() {
        return identity;
    }

    /// Returns how stack frames and checks name the function, as in `update.<lambda>`.
    public String displayText() {
        return identity.displayText();
    }

    public CaptureLayout layout() {
        return layout;
    }

    /// Returns the method handle a call through a value of this slot invokes, of type `(FunctionValue, P...)R`.
    ///
    /// @throws IllegalStateException if the slot is not linked yet
    public MethodHandle target() {
        var linked = target;
        if (linked == null) {
            throw new IllegalStateException("the slot is not linked yet: ".concat(displayText()));
        }
        return linked;
    }

    /// Returns a new value of this slot, with neutral captures that generated code then writes with the `init`
    /// methods of [FunctionValue] (design F4): mortal with one holder if its layout has a counted capture,
    /// immortal otherwise (F3).
    public FunctionValue newValue() {
        RuntimeHooks.reach(RuntimeHooks.ALLOCATION);
        return new FunctionValue(this, holdersOfNewValue());
    }

    /// Returns the holders a new heap value of this slot starts with: one if it is mortal, or those of an
    /// immortal value (F3).
    int holdersOfNewValue() {
        return layout.hasCountedCaptures() ? 1 : Counted.IMMORTAL_HOLDERS;
    }

    /// Returns the installation's immortal value of this slot (design 2.2, F3): the value of a named function,
    /// a capture-free lambda or a published path, the same object at every call.
    ///
    /// @throws IllegalStateException if the slot's values have captures
    public FunctionValue immortalValue() {
        if (!layout.isEmpty()) {
            throw new IllegalStateException(
                    "only a function without captures has an immortal value: ".concat(displayText()));
        }
        var value = immortalValue;
        if (value == null) {
            value = new FunctionValue(this, Counted.IMMORTAL_HOLDERS);
            immortalValue = value;
        }
        return value;
    }

    /// Returns whether the slot was retired ([#retire(String)]): its values are unavailable (milestone 7 design
    /// 4.2). For the runtime.
    public boolean isRetired() {
        return retired;
    }

    /// Returns whether `value` is the installation's immortal value of this slot, the one constant of a function
    /// without captures (F3).
    boolean isInstallationConstant(FunctionValue value) {
        return immortalValue == value;
    }

    /// Returns the proxy of the installation's immortal value cached for `functionalInterface`, or `null` if there
    /// is none (milestone 6 design 5.2).
    @Nullable
    Object cachedProxy(Class<?> functionalInterface) {
        return proxyInterface == functionalInterface ? cachedProxy : null;
    }

    /// Caches `proxy`, the proxy of the installation's immortal value for `functionalInterface`, unless a proxy
    /// for another interface is cached already: the cache holds one interface, the first one converted to.
    void cacheProxy(Class<?> functionalInterface, Object proxy) {
        if (proxyInterface == null) {
            proxyInterface = functionalInterface;
            cachedProxy = proxy;
        }
    }

    /// Returns the value behind the proxy cached for this slot, the installation's immortal value, or `null` if no
    /// proxy is cached; for the checks of tests, which walk what Java holds (milestone 6 design F11 rule 8).
    public @Nullable FunctionValue proxiedValue() {
        return cachedProxy == null ? null : immortalValue;
    }

    /// Retires this slot, whose module's installation failed (milestone 6 design 2.5): its target becomes a
    /// handle of the same type that throws the `function unavailable` trap naming the module `moduleName`, so
    /// that every value of the slot, the heap copies and the frozen copies behind Java proxies included, traps
    /// when it is called. The trap is raised inside the target, so its innermost script frame is the caller's.
    ///
    /// @throws IllegalStateException if the slot is not linked
    public void retire(String moduleName) {
        target = createUnavailableTarget(target().type(), moduleName);
        callee = null;
        retired = true;
    }

    /// Makes this slot, which a reload keeps, the slot of the function `newIdentity`, whose calls invoke
    /// `newTarget`, which calls `newCallee` (milestone 7 design 11.2, S8): its values, those Java holds
    /// included, run the new code. For the runtime.
    ///
    /// @throws IllegalStateException if the slot is not linked or is retired
    /// @throws IllegalArgumentException if `newTarget` is not of the type of the slot's target
    public void rebind(FunctionIdentity newIdentity, MethodHandle newTarget, Object newCallee) {
        if (retired) {
            throw new IllegalStateException("a retired slot cannot be rebound: ".concat(displayText()));
        }
        if (!target().type().equals(newTarget.type())) {
            throw new IllegalArgumentException("the new target of a kept slot has another type: "
                    .concat(newTarget.type().toString()));
        }
        identity = newIdentity;
        target = newTarget;
        callee = newCallee;
    }

    /// Gives this slot back the identity `formerIdentity`, the target `formerTarget`, which calls
    /// `formerCallee`, and the retirement `formerlyRetired` it had before a reload changed it, which the reload's
    /// rollback undoes (milestone 7 design 11.5). For the runtime.
    public void reinstate(
            FunctionIdentity formerIdentity,
            MethodHandle formerTarget,
            @Nullable Object formerCallee,
            boolean formerlyRetired) {
        identity = formerIdentity;
        target = formerTarget;
        callee = formerCallee;
        retired = formerlyRetired;
    }

    /// Links an [unlinked][#unlinked] slot as a retired one (milestone 7 design B5): a restored unavailable value's,
    /// whose target, of type `type`, `(FunctionValue, P...)R`, throws the `function unavailable` trap naming the
    /// module `moduleName`. For the runtime.
    ///
    /// @throws IllegalStateException if the slot is linked already
    public void linkUnavailable(MethodType type, String moduleName) {
        if (this.target != null) {
            throw new IllegalStateException("the slot is linked already: ".concat(displayText()));
        }
        target = createUnavailableTarget(type, moduleName);
        retired = true;
    }

    /// Returns what the slot's target calls, for the checks of tests: the target itself, or the method handle
    /// or script call site of the slot's module that the target calls with the function value dropped; `null`
    /// if the slot is not linked or is retired.
    public @Nullable Object callee() {
        return callee;
    }

    /// Returns whether the slot is linked to a target. For the runtime.
    public boolean isLinked() {
        return target != null;
    }

    /// Returns whether this is the poison slot of a popped scoped value.
    public boolean isPoisoned() {
        return poppedAt != null;
    }

    /// Returns a poison slot of this slot for a value popped where `poppedAt` was created; its target has this
    /// slot's type and throws [FunctionValue#poisonError(FunctionValue)]'s error.
    FunctionSlot poisoned(Throwable poppedAt) {
        var poisoning = poisonTarget;
        if (poisoning == null) {
            poisoning = createPoisonTarget(target().type());
            poisonTarget = poisoning;
        }
        return new FunctionSlot(identity, layout, poisoning, poppedAt);
    }

    /// Returns where the value given this poison slot was popped; `null` for a slot that is not a poison slot.
    @Nullable
    Throwable poppedAt() {
        return poppedAt;
    }

    /// Returns a method handle of type `type`, `(FunctionValue, P...)R`, that throws the `function unavailable`
    /// trap naming the module `moduleName`.
    /// Returns a method handle of type `type` that traps with `function unavailable`, naming the module
    /// `moduleName`: the target of a retired slot, and of a call site a reload retires (milestone 7 design 11.2).
    /// For the runtime.
    public static MethodHandle unavailableTarget(MethodType type, String moduleName) {
        return createUnavailableTarget(type, moduleName);
    }

    private static MethodHandle createUnavailableTarget(MethodType type, String moduleName) {
        MethodHandle trapOf;
        try {
            trapOf = MethodHandles.lookup()
                    .findStatic(
                            Traps.class, "functionUnavailable", MethodType.methodType(ScriptTrap.class, String.class));
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("the trap of retired function slots cannot be found", exception);
        }
        // ()ScriptTrap collected into (ScriptTrap)R, giving ()R: creates the trap where the call is made, then throws
        // it.
        var trap = MethodHandles.insertArguments(trapOf, 0, moduleName);
        var thrower = MethodHandles.throwException(type.returnType(), ScriptTrap.class);
        var throwing = MethodHandles.collectArguments(thrower, 0, trap);
        return MethodHandles.dropArguments(throwing, 0, type.parameterList());
    }

    /// Returns a method handle of type `type`, `(FunctionValue, P...)R`, that throws the poison error of the
    /// value it is called with.
    private static MethodHandle createPoisonTarget(MethodType type) {
        MethodHandle errorOf;
        try {
            errorOf = MethodHandles.lookup()
                    .findStatic(
                            FunctionValue.class,
                            "poisonError",
                            MethodType.methodType(AssertionError.class, FunctionValue.class));
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("the poison error of function values cannot be found", exception);
        }
        // (AssertionError)R, then (FunctionValue)R: throws the error of the value.
        var thrower = MethodHandles.throwException(type.returnType(), AssertionError.class);
        var throwing = MethodHandles.filterArguments(thrower, 0, errorOf);
        return MethodHandles.dropArguments(throwing, 1, type.parameterList().subList(1, type.parameterCount()));
    }
}
