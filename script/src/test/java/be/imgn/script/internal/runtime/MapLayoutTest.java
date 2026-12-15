package be.imgn.script.internal.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.internal.runtime.support.ColumnShape;
import be.imgn.script.internal.runtime.support.MapStorage;
import be.imgn.script.internal.runtime.support.Meter;
import java.util.Arrays;
import java.util.Random;
import java.util.function.IntUnaryOperator;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// The index of a metered map is a function of its live keys (milestone 8 design EB5): after every insertion
/// and removal of a random sequence, the live index equals, slot by slot, the one that inserting the live
/// entries in entry order into an empty index of `2 × cap(length)` slots builds, which is what a restore
/// builds. A tombstone left by a removal, an index sized by the capacity, or a rebuild out of entry order fails
/// it.
class MapLayoutTest {

    /// The operations of each random sequence.
    private static final int OPERATIONS = 4_000;

    /// The keys a sequence draws from: enough for the length to cross several powers of two both ways.
    private static final int KEYS = 300;

    /// The shift that mixes a hash's high bits into its low ones before they choose a slot (design 4.4).
    private static final int HASH_SPREAD_SHIFT = 16;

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

    /// Returns the index that inserting the live entries of `map` in entry order builds, by linear probing from
    /// each hash's first slot, in an empty index of twice the smallest of 8, 16, 32 and so on that is at least the
    /// length.
    private static int[] freshIndex(MapStorage map) {
        var cap = 8;
        while (cap < map.length()) {
            cap *= 2;
        }
        var index = new int[2 * cap];
        Arrays.fill(index, -1);
        for (var entry = 0; entry < map.entryCount(); entry++) {
            if (map.isLive(entry)) {
                var hash = map.hashColumn()[entry];
                var slot = (hash ^ (hash >>> HASH_SPREAD_SHIFT)) & (index.length - 1);
                while (index[slot] >= 0) {
                    slot = (slot + 1) & (index.length - 1);
                }
                index[slot] = entry;
            }
        }
        return index;
    }
}
