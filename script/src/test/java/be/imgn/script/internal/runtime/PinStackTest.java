package be.imgn.script.internal.runtime;

import static be.imgn.script.internal.runtime.ColumnStorageTest.INTEGERS;
import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.ScriptTrap;
import be.imgn.script.TrapKind;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.runtime.support.BorrowChecks;
import be.imgn.script.internal.runtime.support.CaptureLayout;
import be.imgn.script.internal.runtime.support.ColumnStorage;
import be.imgn.script.internal.runtime.support.FunctionSlot;
import be.imgn.script.internal.runtime.support.FunctionValue;
import be.imgn.script.internal.runtime.support.JavaAdapter;
import be.imgn.script.internal.runtime.support.MapStorage;
import be.imgn.script.internal.runtime.support.PinStack;
import be.imgn.script.internal.runtime.support.ReturnRegisters;
import java.lang.invoke.MethodHandleProxies;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntUnaryOperator;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;

/// The VM's pin stack (milestone 5 design 3.2), and its unwinding by the host entries (design 8.6).
class PinStackTest {

    /// More scoped values than the arena holds at first, so that it grows.
    private static final int ARENA_PUSHES = 17;

    private final PinStack pinStack = new PinStack();
    private final HostEntryState entryState = new HostEntryState(new ReturnRegisters(), pinStack, List::of);
    private final ColumnStorage outerStorage = ColumnStorage.create(INTEGERS, 0);
    private final ColumnStorage innerStorage = ColumnStorage.create(INTEGERS, 0);
    private int depthAfterInnerTrap = -1;
    private int nestingInside = -1;
    private int pinsAfterInnerTrap = -1;
    private int arenaTopAfterInnerTrap = -1;
    private int capturedAfterInnerTrap = -1;

    @Test
    void aCountingProtectionPushesAnEntryAndAddsAHolder() {
        var storage = ColumnStorage.create(INTEGERS, 0);
        var depth = pinStack.depth();

        pinStack.protect(storage);

        assertThat(depth).isZero();
        assertThat(pinStack.depth()).isOne();
        assertThat(pinStack.entryAt(0)).isSameAs(storage);
        assertThat(pinStack.kindAt(0)).isEqualTo(PinStack.COUNTING);
        assertThat(storage.holders()).isEqualTo(2);
        assertThat(storage.pins()).isZero();
        assertThat(storage.lends()).isZero();
    }

    @Test
    void protectingNullPushesNothing() {
        pinStack.protect((ColumnStorage) null);

        assertThat(pinStack.depth()).isZero();
    }

    @Test
    void unwindingPopsTheEntriesAboveTheDepthAndReleasesThem() {
        var first = ColumnStorage.create(INTEGERS, 0);
        var second = ColumnStorage.create(INTEGERS, 0);
        pinStack.protect(first);
        var depth = pinStack.depth();
        pinStack.protect(second);
        pinStack.protect(second);

        pinStack.unwindTo(depth);

        assertThat(pinStack.depth()).isOne();
        assertThat(pinStack.entryAt(1)).isNull();
        assertThat(second.holders()).isOne();
        assertThat(first.holders()).isEqualTo(2);
    }

    /// Every exit of an operation may unwind: an exit that finds the stack at or below its depth does nothing.
    @Test
    void exitsByDepthAreIdempotent() {
        var storage = ColumnStorage.create(INTEGERS, 0);
        pinStack.protect(storage);

        pinStack.unwindTo(0);
        pinStack.unwindTo(0);
        pinStack.unwindTo(1);

        assertThat(pinStack.depth()).isZero();
        assertThat(storage.holders()).isOne();
    }

    /// A protection outliving every other holder is the last: undoing it releases the storage and its contents.
    @Test
    void aProtectionThatWasTheLastHolderReleasesTheContents() {
        var list = ColumnStorageTest.listOfLists(1);
        var element = (ColumnStorage) list.referenceColumn(0)[0];
        pinStack.protect(list);
        ColumnStorage.release(list);
        assertThat(list.holders()).isOne();

        pinStack.unwindTo(0);

        assertThat(list.holders()).isZero();
        assertThat(element.holders()).isZero();
    }

    /// A map is pinned, lent and protected as arrays and lists are, and an unwinding undoes each, a counting
    /// protection that was the last holder releasing the map's lists.
    @Test
    void mapsArePinnedLentAndProtected() {
        var pinned = MapStorageTest.mapOfLists(1);
        var protectedMap = MapStorageTest.mapOfLists(1);
        var list = (ColumnStorage) protectedMap.referenceColumn(0)[0];
        pinStack.pin(pinned);
        pinStack.protect(pinned);
        pinStack.protect(protectedMap);
        pinStack.protect((MapStorage) null);
        MapStorage.release(protectedMap);

        assertThat(pinStack.depth()).isEqualTo(3);
        assertThat(pinned.pins()).isOne();
        assertThat(pinned.lends()).isOne();
        assertThat(protectedMap.holders()).isOne();
        assertThat(pinStack.kindAt(1)).isEqualTo(PinStack.LENDING);
        assertThat(pinStack.entryAt(2)).isSameAs(protectedMap);

        pinStack.unwindTo(0);

        assertThat(pinned.pins()).isZero();
        assertThat(pinned.lends()).isZero();
        assertThat(pinned.holders()).isOne();
        assertThat(protectedMap.holders()).isZero();
        assertThat(list.holders()).isZero();
    }

    @Test
    void theStackGrowsAsDeepAsItIsProtected() {
        var storage = ColumnStorage.create(INTEGERS, 0);
        var protections = 100;

        for (var index = 0; index < protections; index++) {
            pinStack.protect(storage);
        }

        assertThat(pinStack.depth()).isEqualTo(protections);
        assertThat(storage.holders()).isEqualTo(protections + 1);
        pinStack.unwindTo(0);
        assertThat(storage.holders()).isOne();
    }

    /// The protections of a trapping call are undone by its host entry, which leaves the counts clean: the cleanup
    /// handlers of the script frames an ordinary trap crosses release their counted references (design 8.6).
    @Test
    void hostEntryUnwindsWithoutMarkingDirty() throws ReflectiveOperationException {
        var entry = runnableEntry("protectInnerAndTrap");

        assertThatThrownBy(entry::run).isInstanceOf(ScriptTrap.class);

        assertThat(pinStack.depth()).isZero();
        assertThat(innerStorage.holders()).isOne();
        assertThat(entryState.countsDirty()).isFalse();
        assertThat(entryState.nesting()).isZero();
    }

    /// A host function that catches the trap of an inner call into the VM leaves the outer call's protections intact:
    /// the inner entry undoes only its own.
    @Test
    void nestedHostEntriesUndoOnlyTheirOwnEntries() throws ReflectiveOperationException {
        var entry = runnableEntry("protectOuterAndCallInner");

        entry.run();

        assertThat(depthAfterInnerTrap).isOne();
        assertThat(pinStack.depth()).isZero();
        assertThat(outerStorage.holders()).isOne();
        assertThat(innerStorage.holders()).isOne();
        assertThat(entryState.nesting()).isZero();
    }

    @Test
    void aPinPushesAPinningEntryAndAddsAPin() {
        var storage = ColumnStorage.create(INTEGERS, 0);

        pinStack.pin(storage);

        assertThat(pinStack.depth()).isOne();
        assertThat(pinStack.entryAt(0)).isSameAs(storage);
        assertThat(pinStack.kindAt(0)).isEqualTo(PinStack.PINNING);
        assertThat(storage.pins()).isOne();
        assertThat(storage.holders()).isOne();
    }

    /// A protection of a pinned storage lends it rather than counting a holder (design 3.1 rule 5).
    @Test
    void protectingAPinnedStorageLendsIt() {
        var storage = ColumnStorage.create(INTEGERS, 0);
        pinStack.pin(storage);

        pinStack.protect(storage);

        assertThat(pinStack.kindAt(1)).isEqualTo(PinStack.LENDING);
        assertThat(storage.lends()).isOne();
        assertThat(storage.holders()).isOne();
        assertThat(storage.isShared()).isTrue();
    }

    @Test
    void pinningALentStorageTrapsAndPushesNothing() {
        var storage = ColumnStorage.create(INTEGERS, 0);
        pinStack.pin(storage);
        pinStack.protect(storage);

        assertThatThrownBy(() -> pinStack.pin(storage))
                .isInstanceOfSatisfying(
                        ScriptTrap.class, trap -> assertThat(trap.kind()).isEqualTo(TrapKind.COLLECTION_BORROWED));
        assertThat(pinStack.depth()).isEqualTo(2);
        assertThat(storage.pins()).isOne();
    }

    /// Unwinding undoes each kind of entry: a loan, a pin and a counting protection, the last one releasing.
    @Test
    void unwindingUndoesPinsLoansAndProtections() {
        var pinned = ColumnStorage.create(INTEGERS, 0);
        var counted = ColumnStorage.create(INTEGERS, 0);
        pinStack.protect(counted);
        pinStack.pin(pinned);
        pinStack.pin(pinned);
        pinStack.protect(pinned);

        pinStack.unwindTo(1);

        assertThat(pinned.pins()).isZero();
        assertThat(pinned.lends()).isZero();
        assertThat(pinned.holders()).isOne();
        assertThat(counted.holders()).isEqualTo(2);
        pinStack.unwindTo(0);
        assertThat(counted.holders()).isOne();
    }

    /// A host function, called in a `for var` loop, that catches the trap of an inner call into the VM leaves the
    /// loop's pin intact: the inner entry undoes only its own entries.
    @Test
    void nestedHostEntriesLeaveTheOuterPins() throws ReflectiveOperationException {
        var entry = runnableEntry("pinOuterAndCallInner");

        entry.run();

        assertThat(depthAfterInnerTrap).isOne();
        assertThat(pinsAfterInnerTrap).isOne();
        assertThat(pinStack.depth()).isZero();
        assertThat(outerStorage.pins()).isZero();
        assertThat(innerStorage.holders()).isOne();
    }

    @Test
    void anEntryThatReturnsCountsItselfInAndOut() throws ReflectiveOperationException {
        var entry = runnableEntry("checkNesting");

        entry.run();

        assertThat(nestingInside).isOne();
        assertThat(entryState.nesting()).isZero();
        assertThat(entryState.countsDirty()).isFalse();
    }

    /// A mortal function value is protected as a storage is (F2, F6): a counting entry and a holder.
    @Test
    void aProtectionOfAMortalFunctionValueCountsIt() {
        var value = FunctionValueTest.countingValue(null, null);

        pinStack.protect(value);

        assertThat(pinStack.entryAt(0)).isSameAs(value);
        assertThat(pinStack.kindAt(0)).isEqualTo(PinStack.COUNTING);
        assertThat(value.holders()).isEqualTo(2);
        pinStack.unwindTo(0);
        assertThat(value.holders()).isOne();
    }

    /// A protection cannot hand a copy back, so one that would bring a mortal value's holders to the immortal
    /// value makes it immortal, as R7 makes a storage (plan amendment 1); the unwinding's release then changes
    /// nothing.
    @Test
    void aProtectionThatWouldSaturateMakesTheValueImmortal() {
        var value = FunctionValueTest.countingValue(null, null);
        value.resetHolders(Integer.MAX_VALUE - 1);

        pinStack.protect(value);
        pinStack.unwindTo(0);

        assertThat(value.isImmortal()).isTrue();
        assertThat(value.holders()).isEqualTo(Integer.MAX_VALUE);
    }

    /// An immortal value, a scoped value and `null` need no protection (F2, F11 rule 1): nothing is pushed.
    @Test
    void aProtectionOfAnUncountedFunctionValuePushesNothing() {
        var constant = new FunctionSlot(FunctionValueTest.LAMBDA, CaptureLayout.none(), FunctionValueTest.target())
                .immortalValue();
        var scoped = pinStack.pushScoped(FunctionValueTest.countingSlot());

        pinStack.protect(constant);
        pinStack.protect(scoped);
        pinStack.protect((FunctionValue) null);

        assertThat(pinStack.depth()).isOne();
        pinStack.unwindTo(0);
    }

    /// The arena (F11 rule 2): each scoped value is the next arena object, pushed as a scoped entry; an
    /// unwinding pops them, the arena's top back where it was, and clears their reference captures, so that the
    /// arena keeps nothing alive; the next push reuses the object.
    @Test
    void scopedValuesArePushedOnTheArenaAndPoppedByTheUnwinding() {
        var list = ColumnStorage.create(INTEGERS, 0);
        var first = pinStack.pushScoped(FunctionValueTest.countingSlot());
        var depth = pinStack.depth();
        var second = pinStack.pushScoped(FunctionValueTest.countingSlot());
        second.initReference(1, list);

        assertThat(List.of(first.isScoped(), second.isScoped())).containsExactly(true, true);
        assertThat(List.of(pinStack.arenaTop(), pinStack.depth())).containsExactly(2, 2);
        assertThat(pinStack.kindAt(1)).isEqualTo(PinStack.SCOPED);
        assertThat(pinStack.entryAt(1)).isSameAs(second);
        pinStack.unwindTo(depth);

        assertThat(List.of(pinStack.arenaTop(), pinStack.depth())).containsExactly(1, 1);
        assertThat(second.referenceCapture(1)).isNull();
        assertThat(list.holders()).isOne();
        assertThat(pinStack.pushScoped(FunctionValueTest.countingSlot())).isSameAs(second);
        pinStack.unwindTo(0);
        assertThat(pinStack.arenaTop()).isZero();
    }

    /// The arena grows as the pin stack does, and an object reused for a slot with more captures grows its
    /// arrays.
    @Test
    void theArenaAndItsObjectsGrow() {
        var plain = new FunctionSlot(FunctionValueTest.LAMBDA, CaptureLayout.none(), FunctionValueTest.target());
        var pushed = new ArrayList<FunctionValue>();
        for (var index = 0; index < ARENA_PUSHES; index++) {
            pushed.add(pinStack.pushScoped(plain));
        }
        pinStack.unwindTo(0);

        var reused = pinStack.pushScoped(FunctionValueTest.countingSlot());
        reused.initInt(0, 2);
        reused.initReference(2, null);

        assertThat(pushed).doesNotHaveDuplicates().hasSize(ARENA_PUSHES);
        assertThat(reused).isSameAs(pushed.getFirst());
        assertThat(reused.intCapture(0)).isEqualTo(2);
        pinStack.unwindTo(0);
    }

    /// A retain of a scoped value (a store, a return, a capture) copies it to the heap, and the scoped values
    /// it captures with it (F11 rules 3 and 5): the copy is mortal, held once, and holds its own copies.
    @Test
    void aRetainOfAScopedValueCopiesItAndTheScopedValuesItCaptures() {
        var list = ColumnStorage.create(INTEGERS, 0);
        var outer = pinStack.pushScoped(FunctionValueTest.countingSlot());
        outer.initInt(0, 5);
        outer.initReference(1, list);
        var inner = pinStack.pushScoped(FunctionValueTest.countingSlot());
        inner.initReference(2, outer);

        var copy = requireNonNull(FunctionValue.retain(inner));
        pinStack.unwindTo(0);

        var copiedOuter = (FunctionValue) requireNonNull(copy.referenceCapture(2));
        assertThat(copy).isNotSameAs(inner);
        assertThat(List.of(copy.isMortal(), copiedOuter.isMortal())).containsExactly(true, true);
        assertThat(copiedOuter).isNotSameAs(outer);
        assertThat(copiedOuter.intCapture(0)).isEqualTo(5);
        assertThat(copiedOuter.referenceCapture(1)).isSameAs(list);
        assertThat(list.holders()).isEqualTo(2);
        FunctionValue.release(copy);
        assertThat(list.holders()).isOne();
    }

    /// A scoped value is borrowed, never owned: a release of one is a compiler bug, which fails loudly.
    @Test
    void aReleaseOfAScopedValueFailsAnAssertion() {
        var scoped = pinStack.pushScoped(FunctionValueTest.countingSlot());

        assertThatThrownBy(() -> FunctionValue.release(scoped))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("borrowed, never owned");
        pinStack.unwindTo(0);
    }

    /// A trap in a nested host entry unwinds only the inner entry's part of the arena (F11 rule 2, design 8.6):
    /// the outer entry's scoped value keeps its captures.
    @Test
    void aNestedEntryLeavesTheOuterArenaEntriesAlone() throws ReflectiveOperationException {
        var entry = runnableEntry("pushScopedAndCallInner");

        entry.run();

        assertThat(List.of(arenaTopAfterInnerTrap, capturedAfterInnerTrap)).containsExactly(1, 1);
        assertThat(List.of(pinStack.arenaTop(), pinStack.depth())).containsExactly(0, 0);
    }

    /// In checking mode (F11 rule 8), the arena reuses no object, and a popped object is poisoned: a call, a
    /// capture read, a retain, a protection, a release, a borrow check and a conversion to Java (milestone 6
    /// design 5.2) of it throw the poison error.
    @Test
    void inCheckingModeAPoppedValueIsPoisoned() {
        var checking = new PinStack(true);
        var scoped = checking.pushScoped(FunctionValueTest.countingSlot());
        checking.unwindTo(0);

        assertThat(scoped.isPopped()).isTrue();
        assertThat(checking.pushScoped(FunctionValueTest.countingSlot())).isNotSameAs(scoped);
        checking.unwindTo(0);
        var target = scoped.target();
        assertPoisoned(() -> {
            var _ = (int) target.invokeExact(scoped, 1);
        });
        assertPoisoned(() -> scoped.intCapture(0));
        assertPoisoned(() -> scoped.referenceCapture(1));
        assertPoisoned(() -> FunctionValue.retain(scoped));
        assertPoisoned(() -> checking.protect(scoped));
        assertPoisoned(() -> FunctionValue.release(scoped));
        assertPoisoned(() -> BorrowChecks.check(scoped, 0, 1, 2));
        assertPoisoned(() -> BorrowChecks.held(scoped, 2));
        assertPoisoned(() -> new JavaAdapter(IntUnaryOperator.class, target).toJava(scoped));
    }

    private static void assertPoisoned(ThrowingCallable use) {
        assertThatThrownBy(use)
                .isInstanceOf(AssertionError.class)
                .hasMessageStartingWith("borrow check: a scoped value of update.<lambda> was used after its arena "
                        + "entry was popped")
                .cause()
                .hasMessage("the arena entry was popped here");
    }

    // The targets below are package-private, not private, because only their method handles use them.

    void protectInnerAndTrap() {
        pinStack.protect(innerStorage);
        throw ApiAccess.factory().newScriptTrap(TrapKind.INVALID_ARGUMENT);
    }

    /// Protects the outer storage, calls an entry that protects the inner one and traps, catches the trap as a host
    /// function may, records the depth, and unwinds its own protection as an operation's end does.
    void protectOuterAndCallInner() throws ReflectiveOperationException {
        var depth = pinStack.depth();
        pinStack.protect(outerStorage);
        var inner = runnableEntry("protectInnerAndTrap");
        try {
            inner.run();
        } catch (ScriptTrap expected) {
            depthAfterInnerTrap = pinStack.depth();
        }
        pinStack.unwindTo(depth);
    }

    /// Pins the outer storage as a `for var` loop does, calls an entry that protects the inner one and traps,
    /// catches the trap as a host function may, records the depth and the pins, and unwinds as the loop's end does.
    void pinOuterAndCallInner() throws ReflectiveOperationException {
        var depth = pinStack.depth();
        pinStack.pin(outerStorage);
        var inner = runnableEntry("protectInnerAndTrap");
        try {
            inner.run();
        } catch (ScriptTrap expected) {
            depthAfterInnerTrap = pinStack.depth();
            pinsAfterInnerTrap = outerStorage.pins();
        }
        pinStack.unwindTo(depth);
    }

    /// Pushes a scoped value capturing a list, calls an entry that pushes another and traps, catches the trap
    /// as a host function may, records the arena's top and the outer value's captured list's holders, and
    /// unwinds.
    void pushScopedAndCallInner() throws ReflectiveOperationException {
        var outer = pinStack.pushScoped(FunctionValueTest.countingSlot());
        outer.initReference(1, outerStorage);
        var inner = runnableEntry("pushScopedAndTrap");
        try {
            inner.run();
        } catch (ScriptTrap expected) {
            arenaTopAfterInnerTrap = pinStack.arenaTop();
            capturedAfterInnerTrap = outer.referenceCapture(1) == outerStorage ? 1 : 0;
        }
        pinStack.unwindTo(0);
    }

    void pushScopedAndTrap() {
        pinStack.pushScoped(FunctionValueTest.countingSlot());
        throw ApiAccess.factory().newScriptTrap(TrapKind.INVALID_ARGUMENT);
    }

    void checkNesting() {
        nestingInside = entryState.nesting();
    }

    private Runnable runnableEntry(String methodName) throws ReflectiveOperationException {
        var target = MethodHandles.lookup()
                .findVirtual(PinStackTest.class, methodName, MethodType.methodType(void.class))
                .bindTo(this);
        return MethodHandleProxies.asInterfaceInstance(Runnable.class, HostEntry.wrap(target, entryState));
    }
}
