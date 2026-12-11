package be.imgn.script.internal.runtime.support;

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
public final class FunctionSlot {

    private final FunctionIdentity identity;
    private final CaptureLayout layout;
    /// The method handle a call invokes; `null` until the slot of a named function is linked, once its unit is
    /// defined.
    private @Nullable MethodHandle target;

    /// Where the value given this poison slot was popped; `null` for a slot that is not a poison slot.
    private final @Nullable Throwable poppedAt;

    /// The installation's immortal value, created by the first [#immortalValue()].
    private @Nullable FunctionValue immortalValue;

    /// The target of this slot's poison slots, created by the first pop under the borrow checker.
    private @Nullable MethodHandle poisonTarget;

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
        if (this.target != null) {
            throw new IllegalStateException("the slot is linked already: ".concat(displayText()));
        }
        requireTakesValueFirst(target);
        this.target = target;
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
