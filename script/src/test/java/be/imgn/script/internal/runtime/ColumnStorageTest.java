package be.imgn.script.internal.runtime;

import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.ScriptTrap;
import be.imgn.script.TrapKind;
import be.imgn.script.internal.runtime.support.CaptureLayout;
import be.imgn.script.internal.runtime.support.ColumnShape;
import be.imgn.script.internal.runtime.support.ColumnStorage;
import be.imgn.script.internal.runtime.support.FunctionSlot;
import be.imgn.script.internal.runtime.support.FunctionValue;
import be.imgn.script.internal.runtime.support.MapStorage;
import be.imgn.script.internal.runtime.support.Meter;
import be.imgn.script.internal.runtime.support.PinStack;
import be.imgn.script.internal.runtime.support.RuntimeHooks;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/// The storage of arrays and lists (milestone 5 design 4.2, 4.3) and its counting (design 2.3, 2.4).
class ColumnStorageTest {

    /// A column of every kind: a tag, a `bool`, an `int`, a `float`, a reference, and a reference holding lists of
    /// `i32`.
    static final ColumnShape EVERY_KIND = new ColumnShape("TZIFRC/{}/Every");

    /// The shape of a list of `i32`.
    static final ColumnShape INTEGERS = new ColumnShape("I//i32");

    /// The shape of a list of lists: one column holding storages.
    static final ColumnShape LISTS = new ColumnShape("C//List<i32>");

    /// The shape of a list of function values: one column holding them (milestone 6 design 2.4).
    static final ColumnShape FUNCTIONS = new ColumnShape("V//fn(i32) -> i32");

    /// The shape of a list of maps: one column holding map storages.
    static final ColumnShape MAPS = new ColumnShape("M//Map<i32, List<i32>>");

    private static final int CHAIN_DEPTH = 1_000_000;

    @Test
    void aShapeCountsTheColumnsOfEachKindAndFindsTheCollectionColumns() {
        var shape = new ColumnShape("RCTIRCZF/{a:0}/Mixed");

        assertThat(shape.tagColumns()).isOne();
        assertThat(shape.boolColumns()).isOne();
        assertThat(shape.intColumns()).isOne();
        assertThat(shape.floatColumns()).isOne();
        assertThat(shape.referenceColumns()).isEqualTo(4);
        assertThat(shape.countedColumnCount()).isEqualTo(2);
        assertThat(shape.countedColumn(0)).isOne();
        assertThat(shape.countedColumn(1)).isEqualTo(3);
        assertThat(shape.displayName()).isEqualTo("Mixed");
        assertThat(shape.descriptor()).isEqualTo("RCTIRCZF/{a:0}/Mixed");
    }

    @Test
    void aShapeRejectsAnUnknownCodeAndADescriptorWithoutSeparator() {
        assertThatThrownBy(() -> new ColumnShape("IX//x")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ColumnShape("I")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void createMakesNeutralColumnsOfEachKindAtExactlyTheLengthHeldOnce() {
        var storage = ColumnStorage.create(EVERY_KIND, 3);

        assertThat(storage.length()).isEqualTo(3);
        assertThat(storage.capacity()).isEqualTo(3);
        assertThat(storage.holders()).isOne();
        assertThat(storage.isImmortal()).isFalse();
        assertThat(storage.tagColumn(0)).containsExactly(0, 0, 0);
        assertThat(storage.boolColumn(0)).containsExactly(false, false, false);
        assertThat(storage.intColumn(0)).containsExactly(0, 0, 0);
        assertThat(storage.floatColumn(0)).containsExactly(0f, 0f, 0f);
        assertThat(storage.referenceColumn(0)).containsExactly(null, null, null);
        assertThat(storage.referenceColumn(1)).containsExactly(null, null, null);
    }

    @Test
    void indicesAreCheckedAgainstTheLengthNotTheCapacity() {
        var storage = ColumnStorage.create(INTEGERS, 1);
        storage.reserveSlot();

        assertThat(storage.checkIndex(0)).isZero();
        assertThat(storage.checkInsertIndex(1)).isOne();
        assertTrap(() -> storage.checkIndex(1));
        assertTrap(() -> storage.checkIndex(-1));
        assertTrap(() -> storage.checkInsertIndex(2));
        assertTrap(() -> storage.checkInsertIndex(-1));
    }

    @Test
    void aListGrowsTo8ThenDoubles() {
        var storage = ColumnStorage.create(INTEGERS, 0);

        appendIntegers(storage, 1);
        assertThat(storage.capacity()).isEqualTo(8);
        appendIntegers(storage, 7);
        assertThat(storage.capacity()).isEqualTo(8);
        appendIntegers(storage, 1);
        assertThat(storage.capacity()).isEqualTo(16);
        appendIntegers(storage, 8);
        assertThat(storage.capacity()).isEqualTo(32);
        assertThat(storage.length()).isEqualTo(17);
        assertThat(storage.intColumn(0)).startsWith(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16);
    }

    /// A storage is created with a length from 0 to the maximum: a negative one is an invalid argument, a larger one
    /// too large, both trapping before anything is allocated (design 4.3).
    @Test
    void createTrapsForANegativeLengthAndForOneAboveTheMaximum() {
        var allocations = new int[1];
        RuntimeHooks.install(point -> {
            if (point.equals(RuntimeHooks.ALLOCATION)) {
                allocations[0]++;
            }
        });
        try {
            assertTrap(() -> ColumnStorage.create(INTEGERS, -1), TrapKind.INVALID_ARGUMENT);
            assertTrap(() -> ColumnStorage.create(INTEGERS, Integer.MAX_VALUE - 7), TrapKind.COLLECTION_TOO_LARGE);
            assertTrap(() -> ColumnStorage.create(INTEGERS, Integer.MAX_VALUE), TrapKind.COLLECTION_TOO_LARGE);
        } finally {
            RuntimeHooks.remove();
        }
        assertThat(allocations[0]).isZero();
    }

    /// With the test-only maximum length, a list grows up to it, its last growth smaller than a doubling, then
    /// traps before changing anything; creation above it traps too.
    @Test
    void aListGrowsToTheMaximumLengthThenTraps() {
        RuntimeHooks.install(new SmallMaximum(12));
        try {
            var storage = ColumnStorage.create(INTEGERS, 0);
            appendIntegers(storage, 9);
            assertThat(storage.capacity()).isEqualTo(12);
            appendIntegers(storage, 3);

            assertTrap(storage::reserveSlot, TrapKind.COLLECTION_TOO_LARGE);
            assertThat(storage.length()).isEqualTo(12);
            assertThat(storage.capacity()).isEqualTo(12);
            assertThat(ColumnStorage.create(INTEGERS, 12).length()).isEqualTo(12);
            assertTrap(() -> ColumnStorage.create(INTEGERS, 13), TrapKind.COLLECTION_TOO_LARGE);
        } finally {
            RuntimeHooks.remove();
        }
    }

    /// `fill` copies element 0 into every element, each column of its kind, and counts the collection element 0
    /// holds once per element; an empty storage is left as it is (design 1.2, R1).
    @Test
    void fillCopiesTheFirstElementAndCountsItsCollectionsOncePerElement() {
        var storage = ColumnStorage.create(EVERY_KIND, 3);
        writeEveryKind(storage, 0, 5);
        var nested = ColumnStorage.create(INTEGERS, 0);
        storage.referenceColumn(1)[0] = nested;

        storage.fill();

        assertThat(storage.intColumn(0)).containsExactly(5, 5, 5);
        assertThat(storage.tagColumn(0)).containsExactly(5, 5, 5);
        assertThat(storage.boolColumn(0)).containsExactly(false, false, false);
        assertThat(storage.floatColumn(0)).containsExactly(5f, 5f, 5f);
        assertThat(storage.referenceColumn(0)).containsExactly("5", "5", "5");
        assertThat(storage.referenceColumn(1)).containsExactly(nested, nested, nested);
        assertThat(nested.holders()).isEqualTo(4);
        var empty = ColumnStorage.create(LISTS, 0);
        empty.fill();
        assertThat(empty.length()).isZero();
    }

    /// `fill` leaves an immortal element as it is, and makes immortal one whose holders would reach the maximum
    /// (R7).
    @Test
    void fillSaturatesTheHoldersOfItsCollection() {
        var storage = ColumnStorage.create(LISTS, 3);
        var nested = ColumnStorage.create(INTEGERS, 0);
        nested.resetCounts(Integer.MAX_VALUE - 2);
        storage.referenceColumn(0)[0] = nested;
        var other = ColumnStorage.create(LISTS, 2);
        var empty = ColumnStorage.createEmpty(INTEGERS);
        other.referenceColumn(0)[0] = empty;

        storage.fill();
        other.fill();

        assertThat(nested.isImmortal()).isTrue();
        assertThat(nested.holders()).isEqualTo(Integer.MAX_VALUE);
        assertThat(empty.holders()).isEqualTo(Integer.MAX_VALUE);
    }

    /// A list of function values holds them in a counted column (milestone 6 design 2.4): `fill` counts element
    /// 0 once per element, a detach retains them, and a clear and the last release release them.
    @Test
    void aListOfFunctionValuesCountsItsElements() {
        var list = ColumnStorage.create(INTEGERS, 0);
        var value = FunctionValueTest.countingValue(list, null);
        var storage = ColumnStorage.create(FUNCTIONS, 3);
        storage.referenceColumn(0)[0] = value;

        storage.fill();
        var copy = storage.detach();

        assertThat(FUNCTIONS.countedColumnCount()).isOne();
        assertThat(copy.referenceColumn(0)).containsExactly(value, value, value);
        assertThat(value.holders()).isEqualTo(7);
        copy.clear();
        assertThat(value.holders()).isEqualTo(4);
        ColumnStorage.release(storage);
        assertThat(value.holders()).isOne();
        FunctionValue.release(value);
        assertThat(value.holders()).isZero();
        assertThat(list.holders()).isZero();
    }

    /// `fill` leaves an immortal value as it is, and gives the elements past the most holders a mortal value
    /// has heap copies of element 0 instead (F3).
    @Test
    void fillCopiesAFunctionValueWhoseHoldersWouldSaturate() {
        var value = FunctionValueTest.countingValue(null, null);
        value.resetHolders(Integer.MAX_VALUE - 2);
        var storage = ColumnStorage.create(FUNCTIONS, 3);
        storage.referenceColumn(0)[0] = value;
        var constant = new FunctionSlot(FunctionValueTest.LAMBDA, CaptureLayout.none(), FunctionValueTest.target())
                .immortalValue();
        var other = ColumnStorage.create(FUNCTIONS, 2);
        other.referenceColumn(0)[0] = constant;

        storage.fill();
        other.fill();

        var elements = storage.referenceColumn(0);
        assertThat(value.holders()).isEqualTo(Integer.MAX_VALUE - 1);
        assertThat(elements[0]).isSameAs(value);
        assertThat(List.of(requireNonNull(elements[1]), requireNonNull(elements[2])))
                .doesNotContain(value)
                .doesNotHaveDuplicates()
                .allSatisfy(copy -> assertThat(((FunctionValue) copy).holders()).isOne());
        assertThat(constant.holders()).isEqualTo(Integer.MAX_VALUE);
    }

    /// An element written beyond the length is unseen until its publication (design 4.3).
    @Test
    void aReservedSlotIsSeenOnlyOncePublished() {
        var storage = ColumnStorage.create(INTEGERS, 0);

        storage.reserveSlot();
        storage.intColumn(0)[storage.length()] = 7;
        assertThat(storage.length()).isZero();
        storage.appendSlot();
        assertThat(storage.length()).isOne();
        assertThat(storage.intColumn(0)[0]).isEqualTo(7);
    }

    @Test
    void anInsertedSlotShiftsTheLaterElementsUpInEveryColumn() {
        var storage = everyKind(3);

        storage.reserveSlot();
        var end = storage.length();
        writeEveryKind(storage, end, 9);
        storage.insertSlot(storage.checkInsertIndex(1));

        assertThat(storage.length()).isEqualTo(4);
        assertThat(storage.intColumn(0)).startsWith(0, 9, 1, 2);
        assertThat(storage.tagColumn(0)).startsWith((byte) 0, (byte) 9, (byte) 1, (byte) 2);
        assertThat(storage.boolColumn(0)).startsWith(true, false, false, true);
        assertThat(storage.floatColumn(0)).startsWith(0f, 9f, 1f, 2f);
        assertThat(storage.referenceColumn(0)).startsWith("0", "9", "1", "2");
    }

    @Test
    void removeAtShiftsDownAndNeutralisesTheVacatedEntryOfEveryKind() {
        var storage = everyKind(3);

        storage.removeAt(0);

        assertThat(storage.length()).isEqualTo(2);
        assertThat(storage.capacity()).isEqualTo(3);
        assertThat(storage.intColumn(0)).containsExactly(1, 2, 0);
        assertThat(storage.tagColumn(0)).containsExactly(1, 2, 0);
        assertThat(storage.boolColumn(0)).containsExactly(false, true, false);
        assertThat(storage.floatColumn(0)).containsExactly(1f, 2f, 0f);
        assertThat(storage.referenceColumn(0)).containsExactly("1", "2", null);
        assertTrap(() -> storage.removeAt(2));
    }

    @Test
    void swapRemoveMovesTheLastIntoThePlaceAndNeutralisesIt() {
        var storage = everyKind(3);

        storage.swapRemove(0);

        assertThat(storage.intColumn(0)).containsExactly(2, 1, 0);
        assertThat(storage.referenceColumn(0)).containsExactly("2", "1", null);
        storage.swapRemove(1);
        assertThat(storage.intColumn(0)).containsExactly(2, 0, 0);
        assertThat(storage.length()).isOne();
        assertTrap(() -> storage.swapRemove(1));
    }

    @Test
    void removeLastNeutralisesTheLastEntryAndTrapsWhenEmpty() {
        var storage = everyKind(1);

        storage.removeLast();

        assertThat(storage.length()).isZero();
        assertThat(storage.referenceColumn(0)).containsExactly((Object) null);
        assertThat(storage.boolColumn(0)).containsExactly(false);
        assertTrap(storage::removeLast);
    }

    /// A removal's element moves to its result: the storage stops holding its collections without releasing them.
    @Test
    void aRemovalLeavesTheRemovedCollectionsCounts() {
        var storage = listOfLists(2);
        var removed = (ColumnStorage) storage.referenceColumn(0)[0];

        storage.removeAt(0);

        assertThat(removed.holders()).isOne();
        assertThat(storage.referenceColumn(0)[1]).isNull();
    }

    @Test
    void clearReleasesTheElementsCollectionsNeutralisesReferencesAndKeepsTheCapacity() {
        var storage = listOfLists(2);
        var first = (ColumnStorage) storage.referenceColumn(0)[0];
        var shared = (ColumnStorage) storage.referenceColumn(0)[1];
        ColumnStorage.retain(shared);

        storage.clear();

        assertThat(storage.length()).isZero();
        assertThat(storage.capacity()).isEqualTo(2);
        assertThat(storage.referenceColumn(0)).containsExactly(null, null);
        assertThat(first.holders()).isZero();
        assertThat(shared.holders()).isOne();
    }

    @Test
    void aDetachCopiesWithTheCapacityAndRetainsTheCollectionEntries() {
        var storage = listOfLists(2);
        storage.reserveSlot();
        var element = (ColumnStorage) storage.referenceColumn(0)[0];
        ColumnStorage.retain(storage);
        assertThat(storage.isShared()).isTrue();

        var copy = storage.detach();

        assertThat(copy.holders()).isOne();
        assertThat(copy.isShared()).isFalse();
        assertThat(copy.length()).isEqualTo(2);
        assertThat(copy.capacity()).isEqualTo(storage.capacity());
        assertThat(copy.referenceColumn(0)[0]).isSameAs(element);
        assertThat(element.holders()).isEqualTo(2);
        assertThat(storage.holders()).isEqualTo(2);
        // The caller publishes the copy, then releases the original.
        ColumnStorage.release(storage);
        assertThat(storage.holders()).isOne();
        ColumnStorage.release(storage);
        assertThat(element.holders()).isOne();
    }

    /// A retain of a pinned storage copies it, since a holder would see the alias writes (design 2.3, R1); the copy
    /// copies the pinned storages it holds too (R6), and retains the others.
    @Test
    void aRetainOfAPinnedStorageCopiesItAndItsPinnedEntries() {
        var pinStack = new PinStack();
        var storage = listOfLists(2);
        var pinnedElement = (ColumnStorage) storage.referenceColumn(0)[0];
        var otherElement = (ColumnStorage) storage.referenceColumn(0)[1];
        pinStack.pin(storage);
        pinStack.pin(pinnedElement);

        var copy = requireNonNull(ColumnStorage.retain(storage));

        assertThat(copy).isNotSameAs(storage);
        assertThat(storage.holders()).isOne();
        assertThat(copy.holders()).isOne();
        assertThat(copy.pins()).isZero();
        assertThat(copy.referenceColumn(0)[0]).isNotSameAs(pinnedElement);
        assertThat(copy.referenceColumn(0)[1]).isSameAs(otherElement);
        assertThat(pinnedElement.holders()).isOne();
        assertThat(otherElement.holders()).isEqualTo(2);
        ColumnStorage.release(copy);
        assertThat(otherElement.holders()).isOne();
        pinStack.unwindTo(0);
    }

    /// Each method that changes the length traps on a pinned storage, and on a lent one, before changing anything
    /// (design 3.1 rules 3 and 5); so do the replacement check and, on a lent storage, a detach.
    @Test
    void theLengthChangesAndTheReplacementCheckTrapOnPinnedAndLentStorages() {
        var pinStack = new PinStack();
        var storage = ColumnStorage.create(INTEGERS, 0);
        appendIntegers(storage, 2);
        var capacity = storage.capacity();
        ColumnStorage.requireReplaceable(storage);
        ColumnStorage.requireReplaceable(null);
        pinStack.pin(storage);
        assertLengthChangesTrap(storage, TrapKind.COLLECTION_MODIFIED_DURING_ITERATION);
        assertThat(storage.isShared()).isFalse();
        pinStack.protect(storage);
        assertLengthChangesTrap(storage, TrapKind.COLLECTION_BORROWED);
        assertTrap(storage::detach, TrapKind.COLLECTION_BORROWED);
        assertThat(storage.length()).isEqualTo(2);
        assertThat(storage.capacity()).isEqualTo(capacity);
        assertThat(storage.intColumn(0)).startsWith(0, 1);
        pinStack.unwindTo(0);
        storage.removeLast();
        assertThat(storage.length()).isOne();
    }

    @Test
    void retainsAndReleasesCountHoldersAndAcceptNull() {
        var storage = ColumnStorage.create(INTEGERS, 0);

        assertThat(ColumnStorage.retain(storage)).isSameAs(storage);
        assertThat(storage.holders()).isEqualTo(2);
        assertThat(ColumnStorage.release(storage)).isNull();
        assertThat(storage.holders()).isOne();
        assertThat(ColumnStorage.retain(null)).isNull();
        assertThat(ColumnStorage.release(null)).isNull();
    }

    @Test
    void theEmptyStorageIsImmortalWhateverItsRetainsAndReleases() {
        var empty = ColumnStorage.createEmpty(INTEGERS);

        assertThat(empty.isImmortal()).isTrue();
        assertThat(empty.holders()).isEqualTo(Integer.MAX_VALUE);
        assertThat(empty.isShared()).isTrue();
        ColumnStorage.retain(empty);
        for (var release = 0; release < 3; release++) {
            ColumnStorage.release(empty);
        }
        assertThat(empty.holders()).isEqualTo(Integer.MAX_VALUE);
        assertThat(empty.isImmortal()).isTrue();
        assertThat(empty.length()).isZero();
    }

    /// A retain that would bring `holders` to `Integer.MAX_VALUE` makes the storage immortal (R7), and more
    /// releases Only an installation's empty storage is an empty constant (milestone 7 design 4.2), which a
    /// save writes as such: a storage saturated by retains is immortal, but a value of the VM's state.
    @Test
    void onlyTheEmptyStorageIsAnEmptyConstant() {
        var empty = ColumnStorage.createEmpty(INTEGERS);
        var saturated = ColumnStorage.create(INTEGERS, 0);
        saturated.resetCounts(Integer.MAX_VALUE - 1);
        ColumnStorage.retain(saturated);

        assertThat(empty.isEmptyConstant()).isTrue();
        assertThat(saturated.isImmortal()).isTrue();
        assertThat(saturated.isEmptyConstant()).isFalse();
        assertThat(ColumnStorage.create(INTEGERS, 0).isEmptyConstant()).isFalse();
    }

    /// than retains then leave it so.
    @Test
    void aStorageSaturatedByRetainsBecomesImmortal() {
        var storage = ColumnStorage.create(INTEGERS, 0);
        storage.resetCounts(Integer.MAX_VALUE - 2);

        ColumnStorage.retain(storage);
        assertThat(storage.isImmortal()).isFalse();
        ColumnStorage.retain(storage);

        assertThat(storage.isImmortal()).isTrue();
        assertThat(storage.holders()).isEqualTo(Integer.MAX_VALUE);
        for (var release = 0; release < 5; release++) {
            ColumnStorage.release(storage);
        }
        assertThat(storage.holders()).isEqualTo(Integer.MAX_VALUE);
        assertThat(storage.isShared()).isTrue();
    }

    @Test
    void aReleaseReachingZeroReleasesTheNestedCollectionsButNotImmortalOnes() {
        var storage = listOfLists(1);
        var element = (ColumnStorage) storage.referenceColumn(0)[0];
        var empty = ColumnStorage.createEmpty(INTEGERS);
        storage.reserveSlot();
        storage.referenceColumn(0)[storage.length()] = empty;
        storage.appendSlot();

        ColumnStorage.release(storage);

        assertThat(storage.holders()).isZero();
        assertThat(element.holders()).isZero();
        assertThat(empty.holders()).isEqualTo(Integer.MAX_VALUE);
    }

    /// The release of nested data walks a work list, not the stack (R6): a chain a million levels deep is released.
    @Test
    void aReleaseWalksAChainOfAMillionLevelsIteratively() {
        var innermost = ColumnStorage.create(INTEGERS, 0);
        var outer = innermost;
        for (var level = 0; level < CHAIN_DEPTH; level++) {
            var holder = ColumnStorage.create(LISTS, 1);
            holder.referenceColumn(0)[0] = outer;
            outer = holder;
        }

        ColumnStorage.release(outer);

        assertThat(outer.holders()).isZero();
        assertThat(innermost.holders()).isZero();
    }

    @Test
    void theRecountsWritesSetTheCountsAndNeutraliseEntriesBeyondTheLength() {
        var storage = everyKind(2);
        storage.reserveSlot();
        writeEveryKind(storage, 2, 5);

        storage.resetCounts(4);
        storage.neutraliseBeyondLength();

        assertThat(storage.holders()).isEqualTo(4);
        assertThat(storage.pins()).isZero();
        assertThat(storage.lends()).isZero();
        assertThat(storage.intColumn(0)[2]).isZero();
        assertThat(storage.referenceColumn(0)[2]).isNull();
        assertThat(storage.boolColumn(0)[2]).isFalse();
    }

    @Test
    void aMapShapeSeparatesTheKeyCodesAndCountsMapColumnsAsCollections() {
        var shape = new ColumnShape("IR:FMC/k=v/string: Map");

        assertThat(shape.isMap()).isTrue();
        assertThat(shape.keyCodes()).isEqualTo("IR");
        assertThat(shape.intColumns()).isOne();
        assertThat(shape.floatColumns()).isOne();
        assertThat(shape.referenceColumns()).isEqualTo(3);
        assertThat(shape.countedColumnCount()).isEqualTo(2);
        assertThat(shape.countedColumn(0)).isOne();
        assertThat(shape.countedColumn(1)).isEqualTo(2);
        assertThat(INTEGERS.isMap()).isFalse();
        assertThat(INTEGERS.keyCodes()).isEmpty();
        assertThat(new ColumnShape(":I//x").keyCodes()).isEmpty();
        assertThatThrownBy(() -> new ColumnShape("I:I:I//x")).isInstanceOf(IllegalArgumentException.class);
    }

    /// A list of maps of lists: the release reaching 0 holders walks both storage classes.
    @Test
    void aReleaseOfAListOfMapsReleasesTheMapsAndTheirLists() {
        var list = ColumnStorage.create(MAPS, 1);
        var map = MapStorageTest.mapOfLists(2);
        var inner = (ColumnStorage) requireNonNull(map.referenceColumn(0)[1]);
        list.referenceColumn(0)[0] = map;

        ColumnStorage.release(list);

        assertThat(map.holders()).isZero();
        assertThat(inner.holders()).isZero();
    }

    /// A chain alternating lists and maps a million levels deep is released without recursion (R6).
    @Test
    void aReleaseWalksAChainMixingListsAndMapsIteratively() {
        var innermost = ColumnStorage.create(INTEGERS, 0);
        var outer = (Object) innermost;
        for (var level = 0; level < CHAIN_DEPTH; level++) {
            if (outer instanceof ColumnStorage list) {
                var holder = MapStorage.create(MapStorageTest.LISTS_BY_INT, 1);
                MapStorageTest.insert(holder, level, list);
                outer = holder;
            } else {
                var holder = ColumnStorage.create(MAPS, 1);
                holder.referenceColumn(0)[0] = outer;
                outer = holder;
            }
        }

        if (outer instanceof ColumnStorage list) {
            ColumnStorage.release(list);
        } else {
            MapStorage.release((MapStorage) outer);
        }

        assertThat(innermost.holders()).isZero();
    }

    /// A detach of a list of maps retains each map, which is then shared by both lists.
    @Test
    void aDetachOfAListOfMapsRetainsTheMaps() {
        var list = ColumnStorage.create(MAPS, 1);
        var map = MapStorageTest.mapOfLists(1);
        list.referenceColumn(0)[0] = map;
        ColumnStorage.retain(list);

        var copy = list.detach();

        assertThat(copy.referenceColumn(0)[0]).isSameAs(map);
        assertThat(map.holders()).isEqualTo(2);
        assertThat(map.isShared()).isTrue();
    }

    /// Returns a storage of [#EVERY_KIND] whose element `i` holds `i` in each column (the tag, the `int`, the `float`
    /// and the reference's text), and whose `bool` is whether `i` is even.
    static ColumnStorage everyKind(int length) {
        var storage = ColumnStorage.create(EVERY_KIND, length);
        for (var index = 0; index < length; index++) {
            writeEveryKind(storage, index, index);
        }
        return storage;
    }

    private static void writeEveryKind(ColumnStorage storage, int entry, int value) {
        storage.tagColumn(0)[entry] = (byte) value;
        storage.boolColumn(0)[entry] = value % 2 == 0;
        storage.intColumn(0)[entry] = value;
        storage.floatColumn(0)[entry] = value;
        storage.referenceColumn(0)[entry] = String.valueOf(value);
    }

    /// Returns a list of `length` lists of `i32`, each empty and held by the list only.
    static ColumnStorage listOfLists(int length) {
        var storage = ColumnStorage.create(LISTS, length);
        for (var index = 0; index < length; index++) {
            storage.referenceColumn(0)[index] = ColumnStorage.create(INTEGERS, 0);
        }
        return storage;
    }

    /// Appends `count` elements to `storage`, a list of `i32`, each its index.
    private static void appendIntegers(ColumnStorage storage, int count) {
        for (var added = 0; added < count; added++) {
            storage.reserveSlot();
            storage.intColumn(0)[storage.length()] = storage.length();
            storage.appendSlot();
        }
    }

    /// `removeMarked` removes the marked elements, keeping the order of the others in every column, releases the
    /// counted entries of the removed ones, neutralises the freed entries and returns how many it removed
    /// (milestone 6 design 4.2, pass 2).
    @Test
    void removeMarkedKeepsTheOrderReleasesTheRemovedCollectionsAndNeutralisesTheFreedEntries() {
        var storage = ColumnStorage.create(EVERY_KIND, 5);
        var elements = new ColumnStorage[5];
        for (var index = 0; index < 5; index++) {
            elements[index] = ColumnStorage.create(INTEGERS, 0);
            storage.tagColumn(0)[index] = (byte) index;
            storage.boolColumn(0)[index] = index % 2 == 0;
            storage.intColumn(0)[index] = index * 10;
            storage.floatColumn(0)[index] = index + 0.5f;
            storage.referenceColumn(0)[index] = "e" + index;
            storage.referenceColumn(1)[index] = elements[index];
        }
        ColumnStorage.retain(elements[1]);
        for (var index = 0; index < 5; index++) {
            storage.markForRemoval(index, index == 1 || index == 2 || index == 4);
        }

        var removed = storage.removeMarked();

        assertThat(removed).isEqualTo(3);
        assertThat(storage.length()).isEqualTo(2);
        assertThat(storage.tagColumn(0)).startsWith(0, 3).endsWith(0, 0, 0);
        assertThat(storage.boolColumn(0)).containsExactly(true, false, false, false, false);
        assertThat(storage.intColumn(0)).containsExactly(0, 30, 0, 0, 0);
        assertThat(storage.floatColumn(0)).containsExactly(0.5f, 3.5f, 0, 0, 0);
        assertThat(storage.referenceColumn(0)).containsExactly("e0", "e3", null, null, null);
        assertThat(storage.referenceColumn(1)).containsExactly(elements[0], elements[3], null, null, null);
        assertThat(elements[1].holders()).isOne();
        assertThat(elements[2].holders()).isZero();
        assertThat(elements[4].holders()).isZero();
        assertThat(elements[0].holders()).isOne();
        assertThat(elements[3].holders()).isOne();
    }

    /// Each pass writes every index's mark, set or cleared, so the marks an abandoned pass left are never read:
    /// a pass that clears every mark removes nothing (milestone 6 design 4.2, plan refinement 15). The marks grow
    /// with the capacity.
    @Test
    void aPassThatClearsEveryMarkRemovesNothingWhateverAnAbandonedPassLeft() {
        var storage = ColumnStorage.create(INTEGERS, 0);
        appendIntegers(storage, 3);
        for (var index = 0; index < 3; index++) {
            storage.markForRemoval(index, true);
        }
        for (var index = 0; index < 3; index++) {
            storage.markForRemoval(index, false);
        }

        assertThat(storage.removeMarked()).isZero();
        assertThat(storage.length()).isEqualTo(3);
        appendIntegers(storage, 100);
        for (var index = 0; index < storage.length(); index++) {
            storage.markForRemoval(index, index >= 64);
        }
        assertThat(storage.removeMarked()).isEqualTo(39);
        assertThat(storage.intColumn(0)[63]).isEqualTo(63);
        assertThat(ColumnStorage.create(INTEGERS, 0).removeMarked()).isZero();
    }

    /// `removeMarked` and the sorts trap on a pinned storage and on a lent one before changing anything; so does
    /// the check `removeWhere` and `sortBy` make before their first pass.
    @Test
    void removeMarkedAndTheSortsTrapOnPinnedAndLentStorages() {
        var pinStack = new PinStack();
        var storage = ColumnStorage.create(INTEGERS, 0);
        appendIntegers(storage, 2);
        storage.markForRemoval(0, true);
        storage.markForRemoval(1, false);
        storage.setIntKey(0, 5);
        storage.setIntKey(1, 1);
        pinStack.pin(storage);
        assertReorderingsTrap(storage, TrapKind.COLLECTION_MODIFIED_DURING_ITERATION);
        pinStack.protect(storage);
        assertReorderingsTrap(storage, TrapKind.COLLECTION_BORROWED);
        assertThat(storage.intColumn(0)).startsWith(0, 1);
        assertThat(storage.length()).isEqualTo(2);
        pinStack.unwindTo(0);
        storage.checkUnpinned();
        assertThat(storage.removeMarked()).isOne();
    }

    private static void assertReorderingsTrap(ColumnStorage storage, TrapKind kind) {
        assertTrap(storage::checkUnpinned, kind);
        assertTrap(storage::removeMarked, kind);
        assertTrap(() -> storage.sortByKeys(false), kind);
        assertTrap(() -> storage.sortElements(false), kind);
    }

    /// The sort is stable, ascending and descending: equal keys keep their order either way; and the order it
    /// finds is applied to every column, through cycles of several lengths.
    @Test
    void sortByKeysIsStableBothWaysAndPermutesEveryColumn() {
        var storage = ColumnStorage.create(EVERY_KIND, 7);
        var keys = new int[] {3, 1, 3, 0, 2, 1, 3};
        for (var index = 0; index < 7; index++) {
            storage.tagColumn(0)[index] = (byte) index;
            storage.boolColumn(0)[index] = index % 3 == 0;
            storage.intColumn(0)[index] = index;
            storage.floatColumn(0)[index] = index;
            storage.referenceColumn(0)[index] = "e" + index;
            storage.setIntKey(index, keys[index]);
        }

        storage.sortByKeys(false);

        assertThat(storage.intColumn(0)).containsExactly(3, 1, 5, 4, 0, 2, 6);
        assertThat(storage.tagColumn(0)).containsExactly(3, 1, 5, 4, 0, 2, 6);
        assertThat(storage.boolColumn(0)).containsExactly(true, false, false, false, true, false, true);
        assertThat(storage.floatColumn(0)).containsExactly(3, 1, 5, 4, 0, 2, 6);
        assertThat(storage.referenceColumn(0)).containsExactly("e3", "e1", "e5", "e4", "e0", "e2", "e6");
        for (var index = 0; index < 7; index++) {
            storage.setIntKey(index, keys[storage.intColumn(0)[index]]);
        }
        storage.sortByKeys(true);
        assertThat(storage.intColumn(0)).containsExactly(0, 2, 6, 4, 1, 5, 3);
        assertThat(storage.referenceColumn(0)).containsExactly("e0", "e2", "e6", "e4", "e1", "e5", "e3");
    }

    /// `f32` keys and elements follow `Float.compare`: `-0.0` before `0.0`, every NaN after positive infinity, the
    /// NaNs in their order and with their bits kept; string keys follow `compareTo`.
    @Test
    void floatAndStringOrdersFollowFloatCompareAndCompareTo() {
        var floats = ColumnStorage.create(new ColumnShape("F//f32"), 6);
        var quiet = Float.intBitsToFloat(0x7fc00001);
        var other = Float.intBitsToFloat(0x7fc00002);
        var values = new float[] {quiet, 0.0f, Float.POSITIVE_INFINITY, -0.0f, other, -1.0f};
        System.arraycopy(values, 0, floats.floatColumn(0), 0, 6);

        floats.sortElements(false);

        var bits = new int[6];
        for (var index = 0; index < 6; index++) {
            bits[index] = Float.floatToRawIntBits(floats.floatColumn(0)[index]);
        }
        assertThat(bits)
                .containsExactly(
                        Float.floatToRawIntBits(-1.0f),
                        Float.floatToRawIntBits(-0.0f),
                        0,
                        Float.floatToRawIntBits(Float.POSITIVE_INFINITY),
                        0x7fc00001,
                        0x7fc00002);
        floats.sortElements(true);
        assertThat(Float.floatToRawIntBits(floats.floatColumn(0)[0])).isEqualTo(0x7fc00001);
        assertThat(Float.floatToRawIntBits(floats.floatColumn(0)[1])).isEqualTo(0x7fc00002);
        assertThat(floats.floatColumn(0)[5]).isEqualTo(-1.0f);
        var integers = ColumnStorage.create(INTEGERS, 3);
        integers.setReferenceKey(0, "b");
        integers.setReferenceKey(1, "B");
        integers.setReferenceKey(2, "a");
        integers.intColumn(0)[1] = 1;
        integers.intColumn(0)[2] = 2;
        integers.sortByKeys(false);
        assertThat(integers.intColumn(0)).containsExactly(1, 2, 0);
    }

    /// The merge sort is bottom-up, so a million elements sort without recursion, in order; so do a million `i32`
    /// elements, which `Arrays.sort` sorts in place.
    @Test
    void aMillionElementsSortWithoutRecursion() {
        var storage = ColumnStorage.create(INTEGERS, CHAIN_DEPTH);
        var column = storage.intColumn(0);
        for (var index = 0; index < CHAIN_DEPTH; index++) {
            column[index] = (int) ((long) index * 7919 % CHAIN_DEPTH);
        }

        storage.sortElements(false);

        for (var index = 0; index < CHAIN_DEPTH; index++) {
            assertThat(column[index]).isEqualTo(index);
        }
        storage.sortElements(true);
        assertThat(column[0]).isEqualTo(CHAIN_DEPTH - 1);
        assertThat(column[CHAIN_DEPTH - 1]).isZero();
        for (var index = 0; index < CHAIN_DEPTH; index++) {
            storage.setIntKey(index, column[index]);
        }
        storage.sortByKeys(false);
        for (var index = 0; index < CHAIN_DEPTH; index++) {
            assertThat(column[index]).isEqualTo(index);
        }
    }

    /// `sort()` and `sortDescending()` of `i32` elements, which `Arrays.sort` sorts in place (milestone 9 design 9,
    /// P1), give exactly the merge sort's result ([ColumnStorage#sortByKeys(boolean)] by the same values), metered
    /// and unmetered, on random, sorted, reversed, run-structured and duplicate-heavy input, short and long: run
    /// structure over 4,096 elements takes the JDK's run-merging path.
    @Test
    void anI32SortGivesTheMergeSortsResult() {
        var metered = new ColumnShape("I//i32", new Meter());
        for (var input : sortInputs()) {
            for (var shape : List.of(INTEGERS, metered)) {
                for (var descending : List.of(false, true)) {
                    var sorted = integers(shape, input);
                    var merged = integers(shape, input);
                    for (var index = 0; index < input.length; index++) {
                        merged.setIntKey(index, input[index]);
                    }

                    sorted.sortElements(descending);
                    merged.sortByKeys(descending);

                    assertThat(Arrays.copyOf(sorted.intColumn(0), input.length))
                            .as("%d elements, descending %s, metered %s", input.length, descending, shape == metered)
                            .containsExactly(Arrays.copyOf(merged.intColumn(0), input.length));
                }
            }
        }
    }

    /// A metered sort of `i32` elements charges what the merge sort of `f32` elements of the same length charges:
    /// the same steps, and the same scratch bytes, though `Arrays.sort` needs no order array (design 9, P1).
    @Test
    void aMeteredI32SortChargesWhatTheMergeSortCharges() {
        var meter = new Meter();
        meter.setLimits(Long.MAX_VALUE / 2, Integer.MAX_VALUE, Long.MAX_VALUE);
        meter.setAllocationLimits(Long.MAX_VALUE / 2, Integer.MAX_VALUE, Integer.MAX_VALUE);
        var ints = ColumnStorage.createMetered(new ColumnShape("I//i32", meter), 1000);
        var floats = ColumnStorage.createMetered(new ColumnShape("F//f32", meter), 1000);
        for (var index = 0; index < 1000; index++) {
            ints.intColumn(0)[index] = (index * 7919) % 1000;
            floats.floatColumn(0)[index] = (index * 7919) % 1000;
        }

        meter.grant(null);
        ints.sortElements(false);
        var intSteps = Long.MAX_VALUE / 2 - meter.stepsLeft();
        var intBytes = Long.MAX_VALUE / 2 - meter.bytesLeft();
        meter.grant(null);
        floats.sortElements(false);

        assertThat(intSteps).isPositive().isEqualTo(Long.MAX_VALUE / 2 - meter.stepsLeft());
        assertThat(intBytes).isPositive().isEqualTo(Long.MAX_VALUE / 2 - meter.bytesLeft());
    }

    /// `removeMarked` with marks spread over several words: every column keeps exactly the unmarked entries in
    /// order, the entries past them are neutral, and each counted object of a removed element, a list or a
    /// function value, is released once, those of the kept ones not at all.
    @Test
    void removeMarkedKeepsTheUnmarkedEntriesOfEveryColumnAndReleasesEachRemovedObjectOnce() {
        var shape = new ColumnShape("TZIFRCV//Mixed");
        var length = 300;
        var storage = ColumnStorage.create(shape, length);
        var lists = new ColumnStorage[length];
        var functions = new FunctionValue[length];
        for (var index = 0; index < length; index++) {
            lists[index] = ColumnStorage.create(INTEGERS, 0);
            functions[index] = FunctionValueTest.countingValue(null, null);
            storage.tagColumn(0)[index] = (byte) index;
            storage.boolColumn(0)[index] = index % 3 == 0;
            storage.intColumn(0)[index] = index;
            storage.floatColumn(0)[index] = index + 0.5f;
            storage.referenceColumn(0)[index] = "e" + index;
            storage.referenceColumn(1)[index] = lists[index];
            storage.referenceColumn(2)[index] = functions[index];
        }
        var random = new Random(9);
        var kept = new ArrayList<Integer>();
        for (var index = 0; index < length; index++) {
            var removed = random.nextInt(3) == 0;
            storage.markForRemoval(index, removed);
            if (!removed) {
                kept.add(index);
            }
        }

        assertThat(storage.removeMarked()).isEqualTo(length - kept.size());

        assertThat(storage.length()).isEqualTo(kept.size());
        for (var position = 0; position < kept.size(); position++) {
            int index = kept.get(position);
            assertThat(storage.tagColumn(0)[position]).isEqualTo((byte) index);
            assertThat(storage.boolColumn(0)[position]).isEqualTo(index % 3 == 0);
            assertThat(storage.intColumn(0)[position]).isEqualTo(index);
            assertThat(storage.floatColumn(0)[position]).isEqualTo(index + 0.5f);
            assertThat(storage.referenceColumn(0)[position]).isEqualTo("e" + index);
            assertThat(storage.referenceColumn(1)[position]).isSameAs(lists[index]);
            assertThat(storage.referenceColumn(2)[position]).isSameAs(functions[index]);
        }
        for (var position = kept.size(); position < length; position++) {
            assertThat(storage.tagColumn(0)[position]).isZero();
            assertThat(storage.boolColumn(0)[position]).isFalse();
            assertThat(storage.intColumn(0)[position]).isZero();
            assertThat(storage.floatColumn(0)[position]).isZero();
            assertThat(storage.referenceColumn(0)[position]).isNull();
            assertThat(storage.referenceColumn(1)[position]).isNull();
            assertThat(storage.referenceColumn(2)[position]).isNull();
        }
        for (var index = 0; index < length; index++) {
            var expected = kept.contains(index) ? 1 : 0;
            assertThat(lists[index].holders()).as("list %d", index).isEqualTo(expected);
            assertThat(functions[index].holders()).as("function %d", index).isEqualTo(expected);
        }
    }

    /// `removeMarked` of a metered storage takes from the VM's size exactly the bytes of the removed elements,
    /// rows and strings, and of a storage of scalars only, their rows (milestone 8 design VS4).
    @Test
    void aMeteredRemovalTakesTheRemovedElementsBytesFromTheSize() {
        for (var descriptor : List.of("IFRZ//Unit", "IFZ//Point")) {
            var meter = new Meter();
            var shape = new ColumnShape(descriptor, meter);
            var storage = ColumnStorage.createMetered(shape, 100);
            for (var index = 0; index < 100; index++) {
                storage.intColumn(0)[index] = index;
                if (shape.referenceColumns() > 0) {
                    storage.referenceColumn(0)[index] = "name" + "x".repeat(index % 7);
                }
            }
            var removedBytes = 0L;
            for (var index = 0; index < 100; index++) {
                var removed = index % 4 != 1;
                storage.markForRemoval(index, removed);
                if (removed) {
                    removedBytes += shape.rowBytes()
                            + (shape.referenceColumns() > 0
                                    ? Meter.referenceBytes(storage.referenceColumn(0)[index])
                                    : 0);
                }
            }
            meter.resetSize(1_000_000);

            storage.removeMarkedMetered();

            assertThat(meter.size()).as(descriptor).isEqualTo(1_000_000 - removedBytes);
            assertThat(storage.length()).isEqualTo(25);
            assertThat(storage.intColumn(0)[24]).isEqualTo(97);
        }
    }

    /// Returns the inputs of the sort tests: empty, one and two elements, then 10,000 random, sorted, reversed,
    /// run-structured (eight ascending runs) and duplicate-heavy (four values) ones, negatives among them.
    private static List<int[]> sortInputs() {
        var random = new Random(16);
        var count = 10_000;
        var randomValues = random.ints(count).toArray();
        var sorted = randomValues.clone();
        Arrays.sort(sorted);
        var reversed = new int[count];
        for (var index = 0; index < count; index++) {
            reversed[index] = sorted[count - 1 - index];
        }
        var runs = new int[count];
        for (var index = 0; index < count; index++) {
            runs[index] = (index % (count / 8)) * 3 - index / (count / 8);
        }
        var duplicates = random.ints(count, -2, 2).toArray();
        return List.of(new int[0], new int[] {-4}, new int[] {7, -7}, randomValues, sorted, reversed, runs, duplicates);
    }

    /// Returns a storage of `shape`, a shape of `i32` elements, holding `values`.
    private static ColumnStorage integers(ColumnShape shape, int[] values) {
        var storage = shape.meter() == null
                ? ColumnStorage.create(shape, values.length)
                : ColumnStorage.createMetered(shape, values.length);
        System.arraycopy(values, 0, storage.intColumn(0), 0, values.length);
        return storage;
    }

    /// A host array's storage is held once and pinned for good (milestone 5 design 6.3): it wraps the host's arrays
    /// themselves, its capacity is its length, so a retain copies exactly the elements, and the check of a place
    /// through it passes until a loan holds it.
    @Test
    void aHostArrayStorageWrapsTheHostsArraysAndIsCopiedAtItsLength() {
        var shape = new ColumnShape("FZ/{}/Spot");
        var storage = ColumnStorage.createHostArray(shape);
        var floats = new float[] {1, 2, 3};
        var flags = new boolean[] {true, false, true};

        assertThat(List.of(storage.holders(), storage.pins(), storage.lends(), storage.length()))
                .containsExactly(1, 1, 0, 0);
        storage.bindHost(2, new Object[] {floats, flags});
        assertThat(storage.floatColumn(0)).isSameAs(floats);
        assertThat(storage.boolColumn(0)).isSameAs(flags);
        assertThat(List.of(storage.length(), storage.capacity())).containsExactly(2, 2);
        var copy = requireNonNull(ColumnStorage.retain(storage));
        assertThat(copy).isNotSameAs(storage);
        assertThat(List.of(copy.length(), copy.capacity(), storage.holders())).containsExactly(2, 2, 1);
        assertThat(copy.floatColumn(0)).containsExactly(1, 2);
        storage.setHostLength(3);
        assertThat(List.of(storage.length(), storage.capacity())).containsExactly(3, 3);
        storage.checkNotLent();
        var pinStack = new PinStack();
        pinStack.protect(storage);
        assertTrap(storage::checkNotLent, TrapKind.COLLECTION_BORROWED);
        pinStack.unwindTo(0);
        storage.checkNotLent();
    }

    /// A metered VM's list has the capacity AL1 gives it (milestone 8 design AL1): its length at creation,
    /// `cap(length)` in a copy, doubled by growth, halved by a removal that leaves a quarter used, and none after a
    /// `clear()` of columns over 256 bytes, while small columns are kept. Catches a capacity kept by history.
    @Test
    void aMeteredListsCapacityFollowsItsLength() {
        var shape = new ColumnShape("I//i32", new Meter());
        var list = ColumnStorage.createMetered(shape, 3);
        assertThat(list.capacity()).isEqualTo(3);
        addInts(list, 97);
        assertThat(list.capacity()).isEqualTo(128);
        while (list.length() > 20) {
            list.removeLastMetered();
        }
        assertThat(list.capacity()).isEqualTo(64);
        assertThat(list.detach().capacity()).isEqualTo(32);
        addInts(list, 60);
        assertThat(list.capacity()).isEqualTo(128);
        list.clear();
        assertThat(list.capacity()).isZero();
        addInts(list, 10);
        assertThat(list.capacity()).isEqualTo(16);
        list.clear();
        assertThat(list.capacity()).isEqualTo(16);
    }

    /// After any sequence of creations, additions, removals, copies and clears, a metered VM's list keeps columns of
    /// at most `max(256, (4 × length + 8) × row)` bytes (milestone 8 design AL1): random sequences, seeded.
    @Test
    void aMeteredListsColumnsStayWithinTheBoundOfItsLength() {
        var shape = new ColumnShape("I//i32", new Meter());
        var random = new Random(8);
        var list = ColumnStorage.createMetered(shape, random.nextInt(100));
        for (var step = 0; step < 20_000; step++) {
            var operation = random.nextInt(10);
            if (operation < 4) {
                addInts(list, 1 + random.nextInt(40));
            } else if (operation < 8 && list.length() > 0) {
                removeOne(list, random.nextInt(3), random.nextInt(list.length()));
            } else if (operation == 8) {
                list = list.detach();
            } else if (random.nextInt(10) == 0) {
                list.clear();
            }
            var bound = Math.max(256, (4L * list.length() + 8) * shape.rowBytes());
            assertThat((long) list.capacity() * shape.rowBytes())
                    .as("columns after step %d, length %d", step, list.length())
                    .isLessThanOrEqualTo(bound);
        }
    }

    /// Adds `count` elements to `list`, a metered VM's list of `i32`, as generated code does.
    private static void addInts(ColumnStorage list, int count) {
        for (var index = 0; index < count; index++) {
            list.reserveSlot();
            list.intColumn(0)[list.length()] = index;
            list.appendSlotMetered();
        }
    }

    /// Removes element `index` of `list`, a metered VM's list, in one of three ways, chosen by `way`.
    private static void removeOne(ColumnStorage list, int way, int index) {
        switch (way) {
            case 0 -> list.removeAtMetered(index);
            case 1 -> list.swapRemoveMetered(index);
            default -> list.removeLastMetered();
        }
    }

    private static void assertTrap(Runnable operation) {
        assertTrap(operation, TrapKind.INDEX_OUT_OF_BOUNDS);
    }

    private static void assertTrap(Runnable operation, TrapKind kind) {
        assertThatThrownBy(operation::run)
                .isInstanceOfSatisfying(
                        ScriptTrap.class, trap -> assertThat(trap.kind()).isEqualTo(kind));
    }

    private static void assertLengthChangesTrap(ColumnStorage storage, TrapKind kind) {
        assertTrap(storage::reserveSlot, kind);
        assertTrap(() -> storage.insertSlot(0), kind);
        assertTrap(() -> storage.removeAt(0), kind);
        assertTrap(() -> storage.swapRemove(0), kind);
        assertTrap(storage::removeLast, kind);
        assertTrap(storage::clear, kind);
        assertTrap(() -> ColumnStorage.requireReplaceable(storage), kind);
    }

    /// A hook that sets the maximum length of arrays and lists, and does nothing at the hook points.
    private record SmallMaximum(int maximum) implements RuntimeHooks.Hook {

        @Override
        public void reached(String point) {
            // Only the maximum length matters here.
        }

        @Override
        public int maximumLength(int standard) {
            return maximum;
        }
    }
}
