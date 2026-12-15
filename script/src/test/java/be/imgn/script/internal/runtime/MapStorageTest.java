package be.imgn.script.internal.runtime;

import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.ScriptTrap;
import be.imgn.script.TrapKind;
import be.imgn.script.internal.runtime.support.ColumnShape;
import be.imgn.script.internal.runtime.support.ColumnStorage;
import be.imgn.script.internal.runtime.support.Floats;
import be.imgn.script.internal.runtime.support.MapStorage;
import be.imgn.script.internal.runtime.support.Meter;
import be.imgn.script.internal.runtime.support.PinStack;
import be.imgn.script.internal.runtime.support.RuntimeHooks;
import be.imgn.script.internal.runtime.support.Strings;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/// The storage of maps (milestone 5 design 4.2, 4.4) and its counting (design 2.3, 2.4). The lookups here probe the
/// index as the generated helpers `$find` and `$slot` do (design 5.3), with the key's own value as its hash unless
/// a test chooses colliding hashes.
class MapStorageTest {

    /// The shape of a `Map<i32, i32>`.
    static final ColumnShape INTS_BY_INT = new ColumnShape("I:I//i32: i32");

    /// The shape of a `Map<i32, List<i32>>`: a key column, then a column holding lists.
    static final ColumnShape LISTS_BY_INT = new ColumnShape("I:C//i32: List<i32>");

    @Test
    void createMakesAnEmptyMapWithRoomForItsEntriesHeldOnce() {
        var map = MapStorage.create(INTS_BY_INT, 3);

        assertThat(map.length()).isZero();
        assertThat(map.entryCount()).isZero();
        assertThat(map.capacity()).isEqualTo(3);
        assertThat(map.holders()).isOne();
        assertThat(map.indexColumn()).hasSize(8).containsOnly(-1);
        assertThat(find(map, 1)).isEqualTo(-1);
    }

    @Test
    void createTrapsForANegativeCapacityAndForOneAboveTheMaximum() {
        assertTrap(() -> MapStorage.create(INTS_BY_INT, -1), TrapKind.INVALID_ARGUMENT);
        assertTrap(() -> MapStorage.create(INTS_BY_INT, (1 << 29) + 1), TrapKind.COLLECTION_TOO_LARGE);
    }

    @Test
    void entriesKeepTheirInsertionOrderAndEachKeyIsFound() {
        var map = MapStorage.create(INTS_BY_INT, 0);
        for (var key = 10; key > 0; key--) {
            insert(map, key, key * 100);
        }

        assertThat(map.length()).isEqualTo(10);
        assertThat(keysOf(map)).containsExactly(10, 9, 8, 7, 6, 5, 4, 3, 2, 1);
        for (var key = 1; key <= 10; key++) {
            assertThat(map.intColumn(1)[find(map, key)]).isEqualTo(key * 100);
        }
        assertThat(find(map, 11)).isEqualTo(-1);
    }

    @Test
    void aMapGrowsTo8ThenDoublesWithAnIndexOfAtLeastTwiceItsCapacity() {
        var map = MapStorage.create(INTS_BY_INT, 1);
        insert(map, 0, 0);
        insert(map, 1, 1);

        assertThat(map.capacity()).isEqualTo(8);
        assertThat(map.indexColumn()).hasSize(16);

        for (var key = 2; key <= 8; key++) {
            insert(map, key, key);
        }

        assertThat(map.capacity()).isEqualTo(16);
        assertThat(map.indexColumn()).hasSize(32);
        assertThat(keysOf(map)).containsExactly(0, 1, 2, 3, 4, 5, 6, 7, 8);
    }

    /// Keys of the same hash probe past each other; a removed one stays a tombstone the probe skips.
    @Test
    void aRemovalLeavesATombstoneThatLookupsOfCollidingKeysProbePast() {
        var map = MapStorage.create(INTS_BY_INT, 4);
        insertWithHash(map, 1, 7, 10);
        insertWithHash(map, 2, 7, 20);
        insertWithHash(map, 3, 7, 30);

        map.removeEntry(findWithHash(map, 2, 7));

        assertThat(map.length()).isEqualTo(2);
        assertThat(map.entryCount()).isEqualTo(3);
        assertThat(map.removedColumn()).startsWith(false, true, false);
        assertThat(map.intColumn(0)[1]).isZero();
        assertThat(map.intColumn(1)[1]).isZero();
        assertThat(map.hashColumn()[1]).isZero();
        assertThat(findWithHash(map, 2, 7)).isEqualTo(-1);
        assertThat(findWithHash(map, 3, 7)).isEqualTo(2);
        assertThat(keysOf(map)).containsExactly(1, 3);
    }

    @Test
    void aRemovedKeyInsertedAgainGoesToTheEnd() {
        var map = MapStorage.create(INTS_BY_INT, 0);
        insert(map, 1, 1);
        insert(map, 2, 2);
        insert(map, 3, 3);

        map.removeEntry(find(map, 1));
        insert(map, 1, 4);

        assertThat(keysOf(map)).containsExactly(2, 3, 1);
        assertThat(map.intColumn(1)[find(map, 1)]).isEqualTo(4);
    }

    @Test
    void anInsertionIntoFullEntriesHalfRemovedCompactsThemKeepingTheirOrder() {
        var map = MapStorage.create(INTS_BY_INT, 0);
        for (var key = 0; key < 8; key++) {
            insert(map, key, key * 10);
        }
        for (var key = 0; key < 8; key += 2) {
            map.removeEntry(find(map, key));
        }

        insert(map, 100, 1000);

        assertThat(map.capacity()).isEqualTo(8);
        assertThat(map.entryCount()).isEqualTo(5);
        assertThat(map.length()).isEqualTo(5);
        assertThat(keysOf(map)).containsExactly(1, 3, 5, 7, 100);
        assertThat(map.removedColumn()).containsOnly(false);
        for (var key : List.of(1, 3, 5, 7)) {
            assertThat(map.intColumn(1)[find(map, key)]).isEqualTo(key * 10);
        }
        assertThat(find(map, 0)).isEqualTo(-1);
        assertThat(map.intColumn(0)).endsWith(0, 0, 0);
    }

    @Test
    void anInsertionIntoFullEntriesLessThanHalfRemovedGrowsThemKeepingTheRemovedOnes() {
        var map = MapStorage.create(INTS_BY_INT, 0);
        for (var key = 0; key < 8; key++) {
            insert(map, key, key);
        }
        map.removeEntry(find(map, 0));
        map.removeEntry(find(map, 1));
        map.removeEntry(find(map, 2));

        insert(map, 8, 8);

        assertThat(map.capacity()).isEqualTo(16);
        assertThat(map.entryCount()).isEqualTo(9);
        assertThat(map.removedColumn()).startsWith(true, true, true, false);
        assertThat(keysOf(map)).containsExactly(3, 4, 5, 6, 7, 8);
        for (var key = 3; key <= 8; key++) {
            assertThat(find(map, key)).isEqualTo(key);
        }
    }

    @Test
    void aMapGrowsToTheMaximumNumberOfEntriesThenTrapsUnlessItCanCompact() {
        RuntimeHooks.install(new SmallMaximum(12));
        try {
            var map = MapStorage.create(INTS_BY_INT, 0);
            for (var key = 0; key < 12; key++) {
                insert(map, key, key);
            }
            assertThat(map.capacity()).isEqualTo(12);
            assertTrap(() -> map.reserveEntry(12), TrapKind.COLLECTION_TOO_LARGE);
            assertThat(map.entryCount()).isEqualTo(12);

            for (var key = 0; key < 6; key++) {
                map.removeEntry(find(map, key));
            }
            insert(map, 12, 12);
            assertThat(keysOf(map)).containsExactly(6, 7, 8, 9, 10, 11, 12);
            assertTrap(() -> MapStorage.create(INTS_BY_INT, 13), TrapKind.COLLECTION_TOO_LARGE);
        } finally {
            RuntimeHooks.remove();
        }
    }

    /// A map at the maximum capacity whose entries are full but hold a removed one is below the maximum number of
    /// entries: an insertion compacts it, even with fewer than half removed, rather than trapping (design 4.4).
    @Test
    void aFullMapAtTheMaximumWithARemovedEntryCompactsRatherThanTraps() {
        RuntimeHooks.install(new SmallMaximum(12));
        try {
            var map = MapStorage.create(INTS_BY_INT, 0);
            for (var key = 0; key < 12; key++) {
                insert(map, key, key * 10);
            }
            map.removeEntry(find(map, 3));

            insert(map, 12, 120);

            assertThat(map.capacity()).isEqualTo(12);
            assertThat(map.length()).isEqualTo(12);
            assertThat(map.entryCount()).isEqualTo(12);
            assertThat(keysOf(map)).containsExactly(0, 1, 2, 4, 5, 6, 7, 8, 9, 10, 11, 12);
            for (var key : keysOf(map)) {
                assertThat(map.intColumn(1)[find(map, key)]).isEqualTo(key * 10);
            }
            assertTrap(() -> map.reserveEntry(13), TrapKind.COLLECTION_TOO_LARGE);
        } finally {
            RuntimeHooks.remove();
        }
    }

    /// A cleared map takes new entries from the first, in order, in the capacity it kept.
    @Test
    void aClearedMapTakesNewEntriesInOrder() {
        var map = MapStorage.create(INTS_BY_INT, 0);
        for (var key = 0; key < 5; key++) {
            insert(map, key, key);
        }
        map.removeEntry(find(map, 2));

        map.clear();
        insert(map, 7, 70);
        insert(map, 2, 20);

        assertThat(map.capacity()).isEqualTo(8);
        assertThat(keysOf(map)).containsExactly(7, 2);
        assertThat(map.intColumn(1)[find(map, 2)]).isEqualTo(20);
        assertThat(find(map, 0)).isEqualTo(-1);
    }

    /// Inserting and removing keys over and over leaves tombstones in the index, which compactions clear: the index
    /// keeps an empty slot, so a lookup of an absent key ends, and the capacity stays that of the live entries.
    @Test
    void insertionsAndRemovalsOverAndOverKeepTheCapacityAndLookupsEnd() {
        var map = MapStorage.create(INTS_BY_INT, 0);
        insert(map, -1, -1);
        for (var key = 0; key < 1_000; key++) {
            insert(map, key, key);
            map.removeEntry(find(map, key));
        }

        assertThat(map.capacity()).isEqualTo(8);
        assertThat(map.length()).isOne();
        assertThat(keysOf(map)).containsExactly(-1);
        assertThat(find(map, 5_000)).isEqualTo(-1);
        assertThat(map.indexColumn()).contains(-1);
    }

    /// A detached copy is changed on its own: a removal and an insertion in it leave the original's entries,
    /// index and order as they were.
    @Test
    void aDetachedCopyIsChangedOnItsOwn() {
        var map = MapStorage.create(INTS_BY_INT, 0);
        for (var key = 0; key < 3; key++) {
            insert(map, key, key);
        }
        MapStorage.retain(map);

        var copy = map.detach();
        copy.removeEntry(find(copy, 0));
        insert(copy, 9, 9);

        assertThat(keysOf(map)).containsExactly(0, 1, 2);
        assertThat(find(map, 9)).isEqualTo(-1);
        assertThat(find(map, 0)).isZero();
        assertThat(keysOf(copy)).containsExactly(1, 2, 9);
    }

    /// Keys follow the identity rule (design 1.3): every NaN hashes as one key, `0.0` and `-0.0` as two, and a
    /// `null` string as 0.
    @Test
    void keyHashesFollowTheIdentityRule() {
        var otherNaN = Float.intBitsToFloat(0x7fc00001);

        assertThat(Floats.keyBits(Float.NaN)).isEqualTo(Floats.keyBits(otherNaN));
        assertThat(Floats.identical(Float.NaN, otherNaN)).isTrue();
        assertThat(Floats.keyBits(0.0f)).isNotEqualTo(Floats.keyBits(-0.0f));
        assertThat(Floats.identical(0.0f, -0.0f)).isFalse();
        assertThat(Floats.keyBits(1.5f)).isEqualTo(Float.floatToIntBits(1.5f));
        assertThat(Strings.hashNullable(null)).isZero();
        assertThat(Strings.hashNullable("sword")).isEqualTo("sword".hashCode());
        assertThat(Strings.equalsNullable(null, null)).isTrue();
        assertThat(Strings.equalsNullable(null, "")).isFalse();
    }

    @Test
    void checkFoundReturnsAnEntryAndTrapsForAnAbsentKey() {
        var map = MapStorage.create(INTS_BY_INT, 1);
        insert(map, 5, 6);

        assertThat(map.checkFound(find(map, 5))).isZero();
        assertTrap(() -> map.checkFound(find(map, 4)), TrapKind.KEY_NOT_FOUND);
    }

    @Test
    void aRemovalMovesTheValuesCollectionsOutWithoutReleasingThem() {
        var map = mapOfLists(2);
        var removed = (ColumnStorage) requireNonNull(map.referenceColumn(0)[0]);

        map.removeEntry(find(map, 0));

        assertThat(removed.holders()).isOne();
        assertThat(map.referenceColumn(0)[0]).isNull();
    }

    @Test
    void clearReleasesTheCollectionsAndEmptiesTheEntriesAndTheIndex() {
        var map = mapOfLists(3);
        var lists = listsOf(map);
        map.removeEntry(find(map, 1));
        var removed = lists.get(1);

        map.clear();

        assertThat(map.length()).isZero();
        assertThat(map.entryCount()).isZero();
        assertThat(map.capacity()).isEqualTo(3);
        assertThat(map.indexColumn()).containsOnly(-1);
        assertThat(map.removedColumn()).containsOnly(false);
        assertThat(map.referenceColumn(0)).containsOnly((Object) null);
        assertThat(lists.get(0).holders()).isZero();
        assertThat(lists.get(2).holders()).isZero();
        assertThat(removed.holders()).isOne();
        assertThat(find(map, 0)).isEqualTo(-1);
    }

    @Test
    void aDetachCopiesTheEntriesTheirOrderAndTheIndexAndRetainsTheLists() {
        var map = mapOfLists(3);
        map.removeEntry(find(map, 1));
        MapStorage.retain(map);

        var copy = map.detach();

        assertThat(copy).isNotSameAs(map);
        assertThat(copy.holders()).isOne();
        assertThat(copy.capacity()).isEqualTo(3);
        assertThat(copy.length()).isEqualTo(2);
        assertThat(keysOf(copy)).containsExactly(0, 2);
        assertThat(find(copy, 2)).isEqualTo(2);
        assertThat(copy.referenceColumn(0)[2]).isSameAs(map.referenceColumn(0)[2]);
        assertThat(((ColumnStorage) requireNonNull(map.referenceColumn(0)[2])).holders())
                .isEqualTo(2);
    }

    @Test
    void aReleaseReachingZeroReleasesTheListsOfTheLiveEntries() {
        var map = mapOfLists(2);
        var lists = listsOf(map);

        MapStorage.release(map);

        assertThat(map.holders()).isZero();
        assertThat(lists).allSatisfy(list -> assertThat(list.holders()).isZero());
    }

    /// A map's function values are counted as its lists are (milestone 6 design 2.4): a retain of the pinned
    /// map copies it and retains the value, and the last releases release it.
    @Test
    void aMapOfFunctionValuesCountsItsValues() {
        var map = MapStorage.create(new ColumnShape("I:V//i32: fn(i32) -> i32"), 1);
        var value = FunctionValueTest.countingValue(null, null);
        map.reserveEntry(4);
        map.intColumn(0)[map.entryCount()] = 4;
        map.referenceColumn(0)[map.entryCount()] = value;
        map.appendEntry();
        var pinStack = new PinStack();
        pinStack.pin(map);

        var copy = requireNonNull(MapStorage.retain(map));
        pinStack.unwindTo(0);

        assertThat(copy.referenceColumn(0)[0]).isSameAs(value);
        assertThat(value.holders()).isEqualTo(2);
        MapStorage.release(copy);
        MapStorage.release(map);
        assertThat(value.holders()).isZero();
    }

    @Test
    void aRetainOfAPinnedMapCopiesItAndItsPinnedLists() {
        var map = mapOfLists(1);
        var list = listsOf(map).getFirst();
        var pinStack = new PinStack();
        pinStack.pin(map);
        pinStack.pin(list);

        var copy = requireNonNull(MapStorage.retain(map));

        assertThat(copy).isNotSameAs(map);
        assertThat(map.holders()).isOne();
        assertThat(copy.referenceColumn(0)[0]).isNotSameAs(list);
        assertThat(list.holders()).isOne();
        pinStack.unwindTo(0);
        assertThat(map.pins()).isZero();
        assertThat(list.pins()).isZero();
    }

    @Test
    void theLengthChangesAndTheReplacementCheckTrapOnPinnedAndLentMaps() {
        var map = mapOfLists(1);
        var pinStack = new PinStack();
        pinStack.pin(map);

        assertLengthChangesTrap(map, TrapKind.COLLECTION_MODIFIED_DURING_ITERATION);

        pinStack.protect(map);

        assertThat(map.lends()).isOne();
        assertThat(map.isShared()).isTrue();
        assertLengthChangesTrap(map, TrapKind.COLLECTION_BORROWED);
        assertTrap(map::detach, TrapKind.COLLECTION_BORROWED);
        assertTrap(() -> pinStack.pin(map), TrapKind.COLLECTION_BORROWED);
        assertThat(map.length()).isOne();
        pinStack.unwindTo(0);
        MapStorage.requireReplaceable(map);
        MapStorage.requireReplaceable(null);
    }

    /// The empty map is an empty constant (milestone 7 design 4.2); a new map is not.
    @Test
    void onlyTheEmptyMapIsAnEmptyConstant() {
        assertThat(MapStorage.createEmpty(INTS_BY_INT).isEmptyConstant()).isTrue();
        assertThat(MapStorage.create(INTS_BY_INT, 0).isEmptyConstant()).isFalse();
    }

    @Test
    void theEmptyMapIsImmortalWhateverItsRetainsAndReleases() {
        var empty = MapStorage.createEmpty(INTS_BY_INT);

        MapStorage.retain(empty);
        MapStorage.release(empty);
        MapStorage.release(empty);

        assertThat(empty.isImmortal()).isTrue();
        assertThat(empty.holders()).isEqualTo(Integer.MAX_VALUE);
        assertThat(empty.isShared()).isTrue();
        assertThat(find(empty, 0)).isEqualTo(-1);
        assertThat(MapStorage.retain(null)).isNull();
        assertThat(MapStorage.release(null)).isNull();
    }

    @Test
    void theRecountsWritesNeutraliseAnUnpublishedEntry() {
        var map = mapOfLists(1);
        var unpublished = ColumnStorage.create(ColumnStorageTest.INTEGERS, 0);
        map.reserveEntry(9);
        map.intColumn(0)[map.entryCount()] = 9;
        map.referenceColumn(0)[map.entryCount()] = unpublished;

        map.resetCounts(3);
        map.neutraliseBeyondLength();

        assertThat(map.holders()).isEqualTo(3);
        assertThat(map.intColumn(0)[1]).isZero();
        assertThat(map.referenceColumn(0)[1]).isNull();
        assertThat(map.hashColumn()[1]).isZero();
        assertThat(find(map, 9)).isEqualTo(-1);
    }

    /// A count walks the live entries only, and its path names a map's entry by its key: a string quoted, a compound
    /// key in parentheses.
    @Test
    void aCountWalksTheLiveEntriesAndNamesThemByKey() {
        var map = MapStorage.create(new ColumnShape("RI:C//(string, i32): List<i32>"), 2);
        var live = ColumnStorage.create(ColumnStorageTest.INTEGERS, 0);
        var removed = ColumnStorage.create(ColumnStorageTest.INTEGERS, 0);
        for (var list : List.of(removed, live)) {
            map.reserveEntry(list.hashCode());
            map.referenceColumn(0)[map.entryCount()] = "sword";
            map.intColumn(0)[map.entryCount()] = map.entryCount() + 2;
            map.referenceColumn(1)[map.entryCount()] = list;
            map.appendEntry();
        }
        map.removeEntry(0);

        var counted = VmCounts.count(List.of(new VmCounts.Root("game.stock", map)));

        assertThat(counted)
                .extracting(VmCounts.CountedObject::path)
                .containsExactly("game.stock", "game.stock[(\"sword\", 3)]");
        assertThat(counted.get(1).object()).isSameAs(live);
        assertThat(counted).noneMatch(found -> found.object() == removed);
    }

    /// Returns a map of `length` lists of `i32`, keyed by `0` to `length - 1`, each list empty and held by the map
    /// only.
    static MapStorage mapOfLists(int length) {
        var map = MapStorage.create(LISTS_BY_INT, length);
        for (var key = 0; key < length; key++) {
            insert(map, key, ColumnStorage.create(ColumnStorageTest.INTEGERS, 0));
        }
        return map;
    }

    /// A metered VM's map has the capacity AL1 gives it (milestone 8 design AL1): its entry count at creation,
    /// doubled by growth, compacted into half when removals leave a quarter used, `cap(length)` in a copy, and none
    /// after a `clear()` of columns over 256 bytes; and its columns stay within `max(256, (4 × length + 8) × row)`
    /// bytes through a seeded random sequence of those operations.
    @Test
    void aMeteredMapsCapacityFollowsItsLength() {
        var shape = new ColumnShape("I:I//i32: i32", new Meter());
        var map = MapStorage.createMetered(shape, 3);
        assertThat(map.capacity()).isEqualTo(3);
        insertMetered(map, 0, 97);
        assertThat(map.capacity()).isEqualTo(128);
        removeMetered(map, 77);
        assertThat(map.capacity()).isEqualTo(64);
        assertThat(map.detach().capacity()).isEqualTo(32);
        map.clear();
        assertThat(map.capacity()).isZero();

        var random = new Random(8);
        var next = 0;
        for (var step = 0; step < 5_000; step++) {
            var operation = random.nextInt(10);
            if (operation < 5) {
                var count = 1 + random.nextInt(40);
                insertMetered(map, next, count);
                next += count;
            } else if (operation < 8) {
                removeMetered(map, random.nextInt(map.length() + 1));
            } else if (operation == 8) {
                map = map.detach();
            } else if (random.nextInt(10) == 0) {
                map.clear();
            }
            var bound = Math.max(256, (4L * map.length() + 8) * shape.rowBytes());
            assertThat((long) map.capacity() * shape.rowBytes())
                    .as("columns after step %d, length %d", step, map.length())
                    .isLessThanOrEqualTo(bound);
        }
    }

    /// Inserts `count` new keys from `first` into `map`, a metered VM's map of `i32` by `i32`, as generated code does.
    private static void insertMetered(MapStorage map, int first, int count) {
        for (var key = first; key < first + count; key++) {
            map.reserveEntry(key);
            map.intColumn(0)[map.entryCount()] = key;
            map.intColumn(1)[map.entryCount()] = key;
            map.appendEntryMetered();
        }
    }

    /// Removes the first `count` live entries of `map`, a metered VM's map.
    private static void removeMetered(MapStorage map, int count) {
        for (var removed = 0; removed < count; removed++) {
            var entry = 0;
            while (!map.isLive(entry)) {
                entry++;
            }
            map.removeEntryMetered(entry);
        }
    }

    /// Inserts `key` with `list`, moved into `map`, a map of [#LISTS_BY_INT].
    static void insert(MapStorage map, int key, ColumnStorage list) {
        map.reserveEntry(key);
        map.intColumn(0)[map.entryCount()] = key;
        map.referenceColumn(0)[map.entryCount()] = list;
        map.appendEntry();
    }

    private static void insert(MapStorage map, int key, int value) {
        insertWithHash(map, key, key, value);
    }

    private static List<ColumnStorage> listsOf(MapStorage map) {
        var lists = new ArrayList<ColumnStorage>();
        for (var entry = 0; entry < map.entryCount(); entry++) {
            lists.add((ColumnStorage) requireNonNull(map.referenceColumn(0)[entry]));
        }
        return lists;
    }

    private static void insertWithHash(MapStorage map, int key, int hash, int value) {
        map.reserveEntry(hash);
        map.intColumn(0)[map.entryCount()] = key;
        map.intColumn(1)[map.entryCount()] = value;
        map.appendEntry();
    }

    private static int find(MapStorage map, int key) {
        return findWithHash(map, key, key);
    }

    /// Returns the entry of `key`, whose hash is `hash`, or -1, as `$find` does.
    private static int findWithHash(MapStorage map, int key, int hash) {
        var slot = map.firstSlot(hash);
        while (map.indexColumn()[slot] >= 0) {
            var entry = map.indexColumn()[slot];
            if (map.hashColumn()[entry] == hash && !map.removedColumn()[entry] && map.intColumn(0)[entry] == key) {
                return entry;
            }
            slot = map.nextSlot(slot);
        }
        return -1;
    }

    /// Returns the keys of the live entries of `map`, whose first column is an `i32` key, in iteration order.
    private static List<Integer> keysOf(MapStorage map) {
        var keys = new ArrayList<Integer>();
        for (var entry = 0; entry < map.entryCount(); entry++) {
            if (map.isLive(entry)) {
                keys.add(map.intColumn(0)[entry]);
            }
        }
        return keys;
    }

    private static void assertTrap(Runnable operation, TrapKind kind) {
        assertThatThrownBy(operation::run)
                .isInstanceOfSatisfying(
                        ScriptTrap.class, trap -> assertThat(trap.kind()).isEqualTo(kind));
    }

    private static void assertLengthChangesTrap(MapStorage map, TrapKind kind) {
        assertTrap(() -> map.reserveEntry(1), kind);
        assertTrap(() -> map.removeEntry(0), kind);
        assertTrap(() -> map.removeEntry(-1), kind);
        assertTrap(map::clear, kind);
        assertTrap(() -> MapStorage.requireReplaceable(map), kind);
    }

    /// A hook that sets the maximum number of entries of maps, and does nothing at the hook points.
    private record SmallMaximum(int maximum) implements RuntimeHooks.Hook {

        @Override
        public void reached(String point) {
            // Only the maximum number of entries matters here.
        }

        @Override
        public int maximumMapEntries(int standard) {
            return maximum;
        }
    }
}
