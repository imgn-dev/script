package be.imgn.script.internal.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.ScriptTrap;
import be.imgn.script.TrapKind;
import be.imgn.script.internal.runtime.support.ColumnShape;
import be.imgn.script.internal.runtime.support.ColumnStorage;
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

    private static final int CHAIN_DEPTH = 1_000_000;

    @Test
    void aShapeCountsTheColumnsOfEachKindAndFindsTheCollectionColumns() {
        var shape = new ColumnShape("RCTIRCZF/{a:0}/Mixed");

        assertThat(shape.tagColumns()).isOne();
        assertThat(shape.boolColumns()).isOne();
        assertThat(shape.intColumns()).isOne();
        assertThat(shape.floatColumns()).isOne();
        assertThat(shape.referenceColumns()).isEqualTo(4);
        assertThat(shape.collectionColumnCount()).isEqualTo(2);
        assertThat(shape.collectionColumn(0)).isOne();
        assertThat(shape.collectionColumn(1)).isEqualTo(3);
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

    /// A retain that would bring `holders` to `Integer.MAX_VALUE` makes the storage immortal (R7), and more releases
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

    private static void assertTrap(Runnable operation) {
        assertThatThrownBy(operation::run)
                .isInstanceOfSatisfying(
                        ScriptTrap.class, trap -> assertThat(trap.kind()).isEqualTo(TrapKind.INDEX_OUT_OF_BOUNDS));
    }
}
