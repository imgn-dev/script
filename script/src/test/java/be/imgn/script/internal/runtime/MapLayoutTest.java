package be.imgn.script.internal.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.internal.runtime.support.ColumnShape;
import be.imgn.script.internal.runtime.support.MapStorage;
import be.imgn.script.internal.runtime.support.Meter;
import be.imgn.script.internal.runtime.support.RuntimeHooks;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import java.util.function.IntUnaryOperator;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/// The index of a metered map is a function of its live keys (milestone 8 design EB5): after every insertion
/// and removal of a random sequence, the live index equals, slot by slot, the one that inserting the live
/// entries in entry order into an empty index of `2 × cap(length)` slots builds, each cluster ordered by first
/// slot and then by entry number, which is what a restore builds. A tombstone left by a removal, an index sized
/// by the capacity, a rebuild out of entry order or a cluster out of order fails it. Removals cost work linear
/// in the number of keys, whatever their order, and keys chosen to collide pay for what their removal moves.
class MapLayoutTest {

    /// The operations of each random sequence.
    private static final int OPERATIONS = 4_000;

    /// The keys a sequence draws from: enough for the length to cross several powers of two both ways.
    private static final int KEYS = 300;

    /// The shift that mixes a hash's high bits into its low ones before they choose a slot (design 4.4).
    private static final int HASH_SPREAD_SHIFT = 16;

    /// The keys of the smaller map whose removal [#removingEveryKeyCostsLinearWork(RemovalOrder)] measures.
    private static final int REMOVED_KEYS = 20_000;

    /// The colliding keys whose removal [#removingCollidingKeysIsChargedForWhatItMoves()] measures.
    private static final int COLLIDING_KEYS = 1_000;

    /// Runs a random sequence of insertions, removals, clears and copies with each key's hash given by the
    /// `hashing`-th function: the key itself, few distinct hashes so that clusters grow long, or hashes whose low
    /// bits all collide.
    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2})
    void theIndexIsAlwaysTheOneItsLiveKeysBuildInEntryOrder(int hashing) {
        IntUnaryOperator hash = switch (hashing) {
            case 0 -> key -> key;
            case 1 -> key -> key % 5;
            default -> key -> key << HASH_SPREAD_SHIFT << 4;
        };
        var random = new Random(hashing);
        var map = MapStorage.create(new ColumnShape("I:I//i32: i32", new Meter()), 0);
        for (var operation = 0; operation < OPERATIONS; operation++) {
            var draw = random.nextInt(100);
            var key = random.nextInt(KEYS);
            if (draw == 0) {
                map.clear();
            } else if (draw == 1) {
                map = map.detach();
            } else if (draw < 55) {
                insert(map, key, hash.applyAsInt(key));
            } else {
                map.removeEntryMetered(find(map, key, hash.applyAsInt(key)));
            }
            assertThat(map.indexColumn()).as("operation %d", operation).containsExactly(freshIndex(map));
        }
    }

    /// The orders in which a test removes the keys `0` to `n - 1`, inserted in increasing order.
    enum RemovalOrder {
        OLDEST_FIRST,
        NEWEST_FIRST,
        SCATTERED;

        List<Integer> keys(int count) {
            var keys = new ArrayList<>(IntStream.range(0, count).boxed().toList());
            if (this == NEWEST_FIRST) {
                Collections.reverse(keys);
            } else if (this == SCATTERED) {
                Collections.shuffle(keys, new Random(count));
            }
            return keys;
        }
    }

    /// Removing every key of a metered map costs work linear in its length whatever the order: the slots the
    /// lookups probe plus the steps the removals charge, which cover the slots a removal scans. Twice the keys cost
    /// at most two and a half times the work, and each key a bounded amount: sequential keys, which fill one
    /// cluster of the index, must not make each removal scan the rest of it.
    @ParameterizedTest
    @EnumSource(RemovalOrder.class)
    @Timeout(60)
    void removingEveryKeyCostsLinearWork(RemovalOrder order) {
        var work = removalWork(REMOVED_KEYS, order);
        var doubledWork = removalWork(2 * REMOVED_KEYS, order);

        assertThat(work).isLessThan(4L * REMOVED_KEYS);
        assertThat(doubledWork).isLessThan(work * 5 / 2);
    }

    /// Keys a script chose to collide, all of one hash, form one cluster: removing the oldest moves every later
    /// one back, and the removal is charged one step per 16 slots it moves before it moves them, so the work stays
    /// within the budget's reach: about `n² / 32` steps for `n` keys removed oldest first.
    @Test
    @Timeout(60)
    void removingCollidingKeysIsChargedForWhatItMoves() {
        var meter = new Meter();
        var map = MapStorage.create(new ColumnShape("I:I//i32: i32", meter), 0);
        for (var key = 0; key < COLLIDING_KEYS; key++) {
            insert(map, key, 0);
        }
        var before = meter.stepsLeft();
        for (var key = 0; key < COLLIDING_KEYS; key++) {
            map.removeEntryMetered(find(map, key, 0));
        }
        var charged = before - meter.stepsLeft();

        var moved = (long) COLLIDING_KEYS * (COLLIDING_KEYS - 1) / 2;
        assertThat(charged).isBetween(moved / Meter.UNITS_PER_STEP, moved / Meter.UNITS_PER_STEP + 4L * COLLIDING_KEYS);
        assertThat(map.length()).isZero();
    }

    /// Keys a script chose to collide, `2^exponent` of them, all of one hash, then one more key added and removed
    /// four times, so that the length crosses the power of two back and forth and each crossing builds the index
    /// anew from the entries: the slots and entries those builds visit (the [RuntimeHooks#MAP_INDEX_WORK] units)
    /// stay within what the additions and removals are charged, at most 4 units per unit of the charged steps, the
    /// same bound at every size, rather than growing with the square of the length.
    @ParameterizedTest
    @ValueSource(ints = {10, 12, 14})
    @Timeout(120)
    void buildingTheIndexOfCollidingKeysIsChargedForItsWork(int exponent) {
        var count = 1 << exponent;
        var meter = new Meter();
        var map = collidingMap(meter, count);

        var crossings = indexWork(meter, () -> {
            for (var round = 0; round < 4; round++) {
                insert(map, count, 0);
                map.removeEntryMetered(find(map, count, 0));
            }
        });

        assertThat(map.length()).isEqualTo(count);
        assertThat(crossings.units()).isPositive().isLessThanOrEqualTo(4L * Meter.UNITS_PER_STEP * crossings.steps());
    }

    /// An addition and a removal that move the length of `2^exponent` keys across the power of two and back, four
    /// times after one round that makes the columns grow: each builds a new index, and the allocation budget is
    /// charged at least the bytes of the index arrays and build scratch they allocate (the
    /// [RuntimeHooks#MAP_INDEX_ALLOCATION] bytes), rather than only the few rows that prepay growth.
    @ParameterizedTest
    @ValueSource(ints = {10, 12, 14})
    @Timeout(60)
    void crossingAPowerOfTwoIsChargedTheIndexItAllocates(int exponent) {
        var count = 1 << exponent;
        var meter = new Meter();
        var map = MapStorage.create(new ColumnShape("I:I//i32: i32", meter), 0);
        for (var key = 0; key <= count; key++) {
            insert(map, key, key);
        }
        map.removeEntryMetered(find(map, count, count));

        var crossings = indexWork(meter, () -> {
            for (var round = 0; round < 4; round++) {
                insert(map, count, count);
                map.removeEntryMetered(find(map, count, count));
            }
        });

        assertThat(map.length()).isEqualTo(count);
        assertThat(crossings.allocated()).isGreaterThan(8L * count);
        assertThat(crossings.charged()).isGreaterThanOrEqualTo(crossings.allocated());
    }

    /// The other builds of the index of `2^exponent` colliding keys stay within what they are charged too, at the
    /// same bound at every size, and are charged at least the bytes of index and scratch they allocate: four
    /// copies of the map, each charged its entries' columns, at most 6 units of work per unit of the charged steps;
    /// the removal of the older half and the additions that fill the entries again, the last of which compacts
    /// them, prepaid by the removals; and the removal of every key, newest first, whose removals pay for the
    /// rebuilds at each power of two and for the compactions into half the capacity, at most 2.
    @ParameterizedTest
    @ValueSource(ints = {10, 12, 14})
    @Timeout(120)
    void copyingCompactingAndEmptyingAMapOfCollidingKeysIsChargedForItsWork(int exponent) {
        var count = 1 << exponent;
        var meter = new Meter();
        var map = collidingMap(meter, count);

        var copies = indexWork(meter, () -> {
            for (var round = 0; round < 4; round++) {
                map.detach();
            }
        });
        var compaction = indexWork(meter, () -> {
            for (var key = 0; key < count / 2; key++) {
                map.removeEntryMetered(find(map, key, 0));
            }
            for (var key = count; key <= count + count / 2; key++) {
                insert(map, key, 0);
            }
        });
        var removals = indexWork(meter, () -> {
            for (var key = count + count / 2; key >= count / 2; key--) {
                map.removeEntryMetered(find(map, key, 0));
            }
        });

        assertThat(map.length()).isZero();
        assertThat(map.capacity()).isLessThan(count);
        assertThat(copies.units()).isPositive().isLessThanOrEqualTo(6L * Meter.UNITS_PER_STEP * copies.steps());
        assertThat(compaction.units()).isPositive().isLessThanOrEqualTo(2L * Meter.UNITS_PER_STEP * compaction.steps());
        assertThat(removals.units()).isPositive().isLessThanOrEqualTo(2L * Meter.UNITS_PER_STEP * removals.steps());
        assertThat(copies.charged()).isGreaterThanOrEqualTo(copies.allocated());
        assertThat(compaction.charged()).isGreaterThanOrEqualTo(compaction.allocated());
        assertThat(removals.charged()).isGreaterThanOrEqualTo(removals.allocated());
    }

    /// Returns a metered map of the keys `0` to `count - 1`, all of hash 0, charged to `meter`.
    private static MapStorage collidingMap(Meter meter, int count) {
        var map = MapStorage.create(new ColumnShape("I:I//i32: i32", meter), 0);
        for (var key = 0; key < count; key++) {
            insert(map, key, 0);
        }
        return map;
    }

    /// Runs `operation` and returns the [RuntimeHooks#MAP_INDEX_WORK] units it reached, the steps `meter` charged
    /// for it, the [RuntimeHooks#MAP_INDEX_ALLOCATION] bytes it reached and the bytes `meter` charged.
    private static IndexWork indexWork(Meter meter, Runnable operation) {
        var units = new long[2];
        var steps = meter.stepsLeft();
        var bytes = meter.bytesLeft();
        RuntimeHooks.install(new RuntimeHooks.Hook() {
            @Override
            public void reached(String point) {}

            @Override
            public void reached(String point, long reached) {
                if (point.equals(RuntimeHooks.MAP_INDEX_WORK)) {
                    units[0] += reached;
                } else if (point.equals(RuntimeHooks.MAP_INDEX_ALLOCATION)) {
                    units[1] += reached;
                }
            }
        });
        try {
            operation.run();
        } finally {
            RuntimeHooks.remove();
        }
        return new IndexWork(units[0], steps - meter.stepsLeft(), units[1], bytes - meter.bytesLeft());
    }
    /// Returns the work of removing every key of a metered map of the keys `0` to `count - 1` in `order`, each
    /// key its own hash: the slots each lookup probes plus the steps the removals charge.
    private static long removalWork(int count, RemovalOrder order) {
        var meter = new Meter();
        var map = MapStorage.create(new ColumnShape("I:I//i32: i32", meter), 0);
        for (var key = 0; key < count; key++) {
            insert(map, key, key);
        }
        var probes = 0L;
        var before = meter.stepsLeft();
        for (var key : order.keys(count)) {
            var slot = map.firstSlot(key);
            probes++;
            while (map.intColumn(0)[map.indexColumn()[slot]] != key) {
                slot = map.nextSlot(slot);
                probes++;
            }
            map.removeEntryMetered(map.indexColumn()[slot]);
        }
        assertThat(map.length()).isZero();
        return probes + before - meter.stepsLeft();
    }

    /// Inserts `key` of hash `hash` if the map does not hold it, as `$slot` and the metered insertion do.
    private static void insert(MapStorage map, int key, int hash) {
        if (find(map, key, hash) >= 0) {
            return;
        }
        map.reserveEntry(hash);
        map.intColumn(0)[map.entryCount()] = key;
        map.intColumn(1)[map.entryCount()] = key;
        map.appendEntryMetered();
    }

    /// Returns the entry of `key`, whose hash is `hash`, or -1, as `$find` does.
    private static int find(MapStorage map, int key, int hash) {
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
    /// Returns the index that inserting the live entries of `map` in entry order builds, in an empty index of
    /// twice the smallest of 8, 16, 32 and so on that is at least the length, each cluster ordered by first slot
    /// and then by entry number. It takes the slots linear probing fills, whatever the order of the insertions,
    /// from a first-come build, then sorts each cluster.
    private static int[] freshIndex(MapStorage map) {
        var cap = 8;
        while (cap < map.length()) {
            cap *= 2;
        }
        var index = new int[2 * cap];
        var mask = index.length - 1;
        Arrays.fill(index, -1);
        for (var entry = 0; entry < map.entryCount(); entry++) {
            if (map.isLive(entry)) {
                var slot = firstSlot(map, entry, mask);
                while (index[slot] >= 0) {
                    slot = (slot + 1) & mask;
                }
                index[slot] = entry;
            }
        }
        var empty = 0;
        while (index[empty] >= 0) {
            empty++;
        }
        var start = -1;
        for (var step = 1; step <= index.length; step++) {
            var slot = (empty + step) & mask;
            if (index[slot] >= 0 && start < 0) {
                start = slot;
            } else if (index[slot] < 0 && start >= 0) {
                sortCluster(map, index, start, (slot - start) & mask);
                start = -1;
            }
        }
        return index;
    }

    /// Sorts the `length` entries of the cluster of `index` from slot `start` by the distance of their first slot
    /// from `start`, then by entry number.
    private static void sortCluster(MapStorage map, int[] index, int start, int length) {
        var mask = index.length - 1;
        var entries = new ArrayList<Integer>();
        for (var offset = 0; offset < length; offset++) {
            entries.add(index[(start + offset) & mask]);
        }
        entries.sort(Comparator.<Integer>comparingInt(entry -> (firstSlot(map, entry, mask) - start) & mask)
                .thenComparingInt(entry -> entry));
        for (var offset = 0; offset < length; offset++) {
            index[(start + offset) & mask] = entries.get(offset);
        }
    }

    /// Returns the first slot the key of `entry` probes in an index of `mask + 1` slots.
    private static int firstSlot(MapStorage map, int entry, int mask) {
        var hash = map.hashColumn()[entry];
        return (hash ^ (hash >>> HASH_SPREAD_SHIFT)) & mask;
    }

    /// The units of index work an operation did and the steps it was charged; the bytes of index and build scratch
    /// it allocated and the bytes it was charged.
    private record IndexWork(long units, long steps, long allocated, long charged) {}
}
