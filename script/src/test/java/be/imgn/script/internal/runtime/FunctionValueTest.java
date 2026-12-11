package be.imgn.script.internal.runtime;

import static be.imgn.script.internal.runtime.ColumnStorageTest.INTEGERS;
import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.internal.runtime.support.CaptureLayout;
import be.imgn.script.internal.runtime.support.ColumnStorage;
import be.imgn.script.internal.runtime.support.FunctionSlot;
import be.imgn.script.internal.runtime.support.FunctionValue;
import be.imgn.script.internal.runtime.support.PinStack;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandleProxies;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/// Function values built from Java (milestone 6 design 2.1, 3): creation, captures, retains, releases and
/// copies.
class FunctionValueTest {

    /// The identity of the slots of the tests: a lambda of `game.update`.
    static final FunctionIdentity LAMBDA = FunctionIdentity.lambda(FunctionIdentity.function("game", "update"), 0, 0);

    /// The layout of [#countingSlot()]: an `int` capture `n`, a `float` capture `x`, and three reference
    /// captures: a string `name`, then `list` and `inner`, counted.
    static final CaptureLayout COUNTING_LAYOUT =
            new CaptureLayout(List.of("n"), List.of("x"), List.of("name", "list", "inner"), 1, 2);

    /// The target of the test slots: [#sum(FunctionValue, int)].
    static final MethodHandle TARGET = findSum();

    private static final int CHAIN_DEPTH = 1_000_000;

    @Test
    void aSlotWhoseLayoutCountsNoCaptureMakesImmortalValues() {
        var slot = new FunctionSlot(LAMBDA, new CaptureLayout(List.of("n"), List.of(), List.of("name")), target());

        var value = slot.newValue();

        assertThat(value.isImmortal()).isTrue();
        assertThat(value.holders()).isEqualTo(Integer.MAX_VALUE);
        assertThat(value.slot()).isSameAs(slot);
    }

    @Test
    void aSlotWhoseLayoutCountsACaptureMakesMortalValuesHeldOnce() {
        var value = countingSlot().newValue();

        assertThat(value.isMortal()).isTrue();
        assertThat(value.holders()).isOne();
    }

    /// An installation's immortal value (design F3) is one object per slot, and only a function without
    /// captures has one.
    @Test
    void theImmortalValueOfASlotIsOneObjectOfAFunctionWithoutCaptures() {
        var slot = new FunctionSlot(FunctionIdentity.function("game", "hit"), CaptureLayout.none(), target());

        assertThat(slot.immortalValue()).isSameAs(slot.immortalValue());
        assertThat(slot.immortalValue().isImmortal()).isTrue();
        assertThatThrownBy(() -> countingSlot().immortalValue())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("update.<lambda>");
    }

    @Test
    void aSlotRejectsATargetThatDoesNotTakeTheValueFirst() {
        var handle = MethodHandles.identity(int.class);

        assertThatThrownBy(() -> new FunctionSlot(LAMBDA, CaptureLayout.none(), handle))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aLayoutRejectsCountedCapturesOutOfOrderOrOutOfRange() {
        assertThatThrownBy(() -> new CaptureLayout(List.of(), List.of(), List.of("a", "b"), 1, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CaptureLayout(List.of(), List.of(), List.of("a"), 1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /// The captures read what creation wrote, and a call through the target passes the value first.
    @Test
    void theCapturesAndTheTargetServeACall() {
        var value = countingValue(ColumnStorage.create(INTEGERS, 0), null);

        assertThat(value.intCapture(0)).isEqualTo(3);
        assertThat(value.floatCapture(0)).isEqualTo(0.5f);
        assertThat(value.referenceCapture(0)).isEqualTo("name");
        assertThat(call(value, 4)).isEqualTo(7);
    }

    /// A capture of a kind the layout has none of is a compiler bug, which fails loudly.
    @Test
    void aMissingCaptureFailsAnAssertion() {
        var value = new FunctionSlot(LAMBDA, CaptureLayout.none(), target()).newValue();

        assertThatThrownBy(() -> value.intCapture(0))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("has no such capture");
    }

    @Test
    void aRetainAddsAHolderAndAReleaseRemovesIt() {
        var value = countingValue(null, null);

        assertThat(FunctionValue.retain(value)).isSameAs(value);
        assertThat(value.holders()).isEqualTo(2);
        assertThat(FunctionValue.release(value)).isNull();
        assertThat(value.holders()).isOne();
        assertThat(FunctionValue.retain(null)).isNull();
        assertThat(FunctionValue.release(null)).isNull();
    }

    @Test
    void retainsAndReleasesLeaveAnImmortalValueAsItIs() {
        var constant = new FunctionSlot(LAMBDA, CaptureLayout.none(), target()).immortalValue();

        assertThat(FunctionValue.retain(constant)).isSameAs(constant);
        FunctionValue.release(constant);
        FunctionValue.release(constant);

        assertThat(constant.holders()).isEqualTo(Integer.MAX_VALUE);
    }

    /// The last release releases the counted captures: a list, a map in a list, and a function value with its
    /// own captured list.
    @Test
    void aReleaseToNoHolderReleasesTheCountedCaptures() {
        var list = ColumnStorage.create(INTEGERS, 0);
        var innerList = ColumnStorage.create(INTEGERS, 0);
        var inner = countingValue(innerList, null);
        var value = countingValue(list, inner);
        ColumnStorage.retain(list);

        FunctionValue.release(value);

        assertThat(value.holders()).isZero();
        assertThat(list.holders()).isOne();
        assertThat(inner.holders()).isZero();
        assertThat(innerList.holders()).isZero();
    }

    /// A release reaching 0 holders walks R6's work list, which chains storages and function values alike: a
    /// chain of a million levels, alternating function values and lists, is released without recursion.
    @Test
    void aDeepChainOfFunctionValuesAndListsIsReleasedWithoutRecursion() {
        var slot = countingSlot();
        var innermost = ColumnStorage.create(INTEGERS, 0);
        var value = countingValue(slot, innermost, null);
        for (var level = 0; level < CHAIN_DEPTH; level++) {
            var list = ColumnStorage.create(ColumnStorageTest.FUNCTIONS, 1);
            list.referenceColumn(0)[0] = value;
            value = countingValue(slot, list, null);
        }

        FunctionValue.release(value);

        assertThat(innermost.holders()).isZero();
    }

    /// A retain that would bring a mortal value's holders to the immortal value returns a heap copy instead
    /// (F3): a mortal value held once, with the same captures, each counted one retained.
    @Test
    void aRetainThatWouldSaturateReturnsAHeapCopy() {
        var list = ColumnStorage.create(INTEGERS, 0);
        var value = countingValue(list, null);
        value.resetHolders(Integer.MAX_VALUE - 1);

        var copy = requireNonNull(FunctionValue.retain(value));

        assertThat(copy).isNotSameAs(value);
        assertThat(copy.holders()).isOne();
        assertThat(value.holders()).isEqualTo(Integer.MAX_VALUE - 1);
        assertThat(copy.referenceCapture(1)).isSameAs(list);
        assertThat(list.holders()).isEqualTo(2);
        assertThat(copy.intCapture(0)).isEqualTo(3);
        assertThat(call(copy, 1)).isEqualTo(4);
    }

    /// A retain of a value that captures a pinned list copies the list, as R1 copies a pinned storage.
    @Test
    void aHeapCopyCopiesACapturedPinnedList() {
        var pinStack = new PinStack();
        var list = ColumnStorage.create(INTEGERS, 0);
        var value = countingValue(list, null);
        value.resetHolders(Integer.MAX_VALUE - 1);
        pinStack.pin(list);

        var copy = requireNonNull(FunctionValue.retain(value));

        assertThat(copy.referenceCapture(1)).isNotSameAs(list);
        assertThat(list.holders()).isOne();
        pinStack.unwindTo(0);
    }

    /// A value whose release reached 0 holders is dead: a retain of it is a compiler bug, which fails loudly.
    @Test
    void aRetainOrAReleaseOfAReleasedValueFailsAnAssertion() {
        var value = countingValue(null, null);
        FunctionValue.release(value);

        assertThatThrownBy(() -> FunctionValue.retain(value))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("update.<lambda>");
        assertThatThrownBy(() -> FunctionValue.release(value)).isInstanceOf(AssertionError.class);
    }

    /// A map held by a value's capture is released with it.
    @Test
    void aCapturedMapIsReleasedWithTheValue() {
        var map = MapStorageTest.mapOfLists(1);
        var list = (ColumnStorage) map.referenceColumn(0)[0];
        var value = countingValue(map, null);

        FunctionValue.release(value);

        assertThat(map.holders()).isZero();
        assertThat(requireNonNull(list).holders()).isZero();
    }

    @Test
    void anIdentityNamesItsEnclosingFunctions() {
        var nested = FunctionIdentity.lambda(LAMBDA, 1, 0);

        assertThat(nested.displayText()).isEqualTo("update.<lambda>.<lambda>");
        assertThat(nested.module()).isEqualTo("game");
        assertThat(nested.kind()).isEqualTo(FunctionIdentity.Kind.LAMBDA);
    }

    /// Returns a slot of [#COUNTING_LAYOUT] whose target is [#sum(FunctionValue, int)].
    static FunctionSlot countingSlot() {
        return new FunctionSlot(LAMBDA, COUNTING_LAYOUT, target());
    }

    /// Returns a new mortal value of [#countingSlot()], held once, capturing `3`, `0.5`, `"name"`, and `list`
    /// and `inner`, both moved in.
    static FunctionValue countingValue(@Nullable Object list, @Nullable FunctionValue inner) {
        return countingValue(countingSlot(), list, inner);
    }

    /// Returns a new value of `slot`, a slot of [#COUNTING_LAYOUT], as [#countingValue(Object, FunctionValue)]
    /// does.
    static FunctionValue countingValue(FunctionSlot slot, @Nullable Object list, @Nullable FunctionValue inner) {
        var value = slot.newValue();
        value.initInt(0, 3);
        value.initFloat(0, 0.5f);
        value.initReference(0, "name");
        value.initReference(1, list);
        value.initReference(2, inner);
        return value;
    }

    /// Returns the target of the test slots: [#sum(FunctionValue, int)].
    static MethodHandle target() {
        return TARGET;
    }

    private static MethodHandle findSum() {
        try {
            return MethodHandles.lookup()
                    .findStatic(
                            FunctionValueTest.class,
                            "sum",
                            MethodType.methodType(int.class, FunctionValue.class, int.class));
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException(exception);
        }
    }

    /// Calls `value` with `argument` through its target, as generated code does.
    static int call(FunctionValue value, int argument) {
        return MethodHandleProxies.asInterfaceInstance(IntCall.class, value.target())
                .call(value, argument);
    }

    // Package-private, not private, because only its method handle uses it.

    /// The body of the test functions: the `int` capture plus the argument.
    static int sum(FunctionValue value, int argument) {
        return value.intCapture(0) + argument;
    }

    /// A call through a function value of the test slots.
    @FunctionalInterface
    public interface IntCall {
        int call(FunctionValue value, int argument);
    }
}
