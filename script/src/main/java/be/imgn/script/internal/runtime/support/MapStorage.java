package be.imgn.script.internal.runtime.support;

import static java.util.Objects.requireNonNull;

import be.imgn.script.ScriptTrap;
import java.util.Arrays;
import org.jspecify.annotations.Nullable;

/// The storage of a map (milestone 5 design 4.2, 4.4): its entries in insertion order, as structure-of-arrays
/// columns ([Columns]) described by a [ColumnShape] whose columns are the key's, then the value's; and three more
/// arrays: `hashes`, each entry's key hash; `removed`, whether each entry was removed; and `index`, an
/// open-addressing table of entry numbers (`-1` for an empty slot), a power of two at least twice the capacity,
/// probed linearly. It keeps the counters of value semantics (design 2.3) that [Storage] describes.
///
/// Generated code hashes a key, finds its entry by probing `index` from [#firstSlot(int)] with [#nextSlot(int)]
/// until an empty slot (absent) or a live entry whose key columns are equal, comparing its hash first when the
/// key has a `string` (the generated helpers `$find` and `$slot`, design 4.4, 5.3), and only reads `index`,
/// `hashes` and `removed`: every write to them is here. An insertion of a new key calls [#reserveEntry(int)],
/// writes the key's and the value's columns at entry [#entryCount()], and publishes the entry with
/// [#appendEntry()]; a removal marks its entry removed, leaving its index slot as a tombstone the probe skips;
/// when the entries are full, an insertion compacts them if at least half are removed, or if any is and the
/// capacity is the maximum, and otherwise grows them, rebuilding the index from `hashes` either way.
///
/// **The index of a metered map** (milestone 8 design EB5) is a function of its live keys, so that its probes,
/// and their charges, are the same before and after a save and a restore: it has `2 × cap(length)` slots
/// ([#cap(int)]), whatever the capacity, and is rebuilt from the live entries in entry order when `cap(length)`
/// changes, a rebuild charged `3 × cap(length) / 16` steps. Each cluster keeps its entries ordered by first slot,
/// then by entry number (Robin Hood hashing): an insertion takes its place in that order and moves the later
/// entries of the cluster one slot on, and a removal deletes its key's slot by backward shift, moving back the
/// later entries up to one at its first slot, which leaves the index as if the key had never been inserted,
/// instead of a tombstone. So the index is always the one inserting the live keys in entry order into an empty
/// index of that size builds, which is what a restore builds; and a removal moves only the entries after it that
/// lie past their first slot, not the rest of a cluster that sequential keys make long. The metered twins
/// ([#appendEntryMetered()], [#removeEntryMetered(int)]) keep it so; the other methods size it by the mode,
/// through one null test of the meter next to the allocation.
///
/// Every method follows R8's order: it allocates everything before it changes anything, and a new entry's columns
/// are written by generated code before the call that publishes it. Entries beyond the entry count, and removed
/// ones, hold neutral values (design 4.1). Every method that changes the length traps before any change while the
/// map is pinned or lent, and so does [#requireReplaceable(MapStorage)] before a store replaces it.
///
/// The methods generated code calls are on the allowlist; the other public methods are for the runtime.
public final class MapStorage extends Storage {

    /// What [#indexLoadedKeys(int[], int[], int, KeyEquality, ProbeBudget)] returns when every entry has its slot.
    public static final int KEYS_INDEXED = -1;

    /// What [#indexLoadedKeys(int[], int[], int, KeyEquality, ProbeBudget)] returns when the budget runs out.
    public static final int BUDGET_EXHAUSTED = -2;

    /// The most entries a map holds: half the largest index, 2^30 slots (design 4.4).
    static final int MAXIMUM_ENTRIES = 1 << 29;

    /// How many times larger full entries grow, and how many index slots there are at least per entry.
    private static final int GROWTH_FACTOR = 2;

    /// A metered VM's map shrinks once at most this fraction of its capacity is live (milestone 8 design AL1).
    private static final int SPARSE_FRACTION = 4;

    /// The shift that mixes a hash's high bits into its low ones before they choose a slot.
    private static final int HASH_SPREAD_SHIFT = 16;

    /// The entry number of an empty index slot.
    private static final int EMPTY_SLOT = -1;

    /// The units of work a metered map's index rebuild costs per entry of `cap(length)`: its two slots per entry,
    /// and the hash each reads (milestone 8 design EB5).
    private static final long REBUILD_UNITS_PER_SLOT = 3;

    /// The passes over its slots of a metered map's index build ([#indexEntriesInOrder(int[])]): zeroing them,
    /// finding the wrapped entries, turning counts into positions, and emptying them.
    private static final int SLOT_PASSES = 4;

    private Columns columns;
    private int[] hashes;
    private boolean[] removed;
    private int[] index;
    private int entryCount;
    private int length;
    private int capacity;

    private MapStorage(ColumnShape shape, Columns columns, int capacity, int[] index, int holders) {
        super(shape, holders);
        this.columns = columns;
        this.capacity = capacity;
        this.hashes = new int[capacity];
        this.removed = new boolean[capacity];
        this.index = index;
    }

    /// Returns a new map of shape `shape` without entries, with room for `capacity` of them, held once: the owned
    /// value of a literal, which reserves an entry per entry it writes. Traps with `invalid argument` for a
    /// negative capacity, and with `collection too large` for a capacity above the maximum (design 4.4), before
    /// allocating anything.
    public static MapStorage create(ColumnShape shape, int capacity) {
        if (capacity < 0) {
            throw Traps.invalidArgument();
        }
        if (capacity > maximumEntries()) {
            throw Traps.collectionTooLarge();
        }
        var meter = shape.meter();
        if (meter != null) {
            meter.grow(shape.headerBytes());
        }
        var columns = Columns.allocate(shape, capacity);
        return new MapStorage(shape, columns, capacity, emptyIndex(meter == null ? capacity : FIRST_CAPACITY), 1);
    }

    /// The metered twin of [#create(ColumnShape, int)] that generated code calls (milestone 8 design 4.3, AL2,
    /// AL7): traps with `collection too large` if the capacity is above the limits' longest collection, then
    /// charges the new map's scalars, `capacity × columns / 16` steps, and its bytes, before creating it. The
    /// runtime's creations, a restore's, are the host's work, not charged.
    public static MapStorage createMetered(ColumnShape shape, int capacity) {
        if (capacity >= 0) {
            var meter = requireNonNull(shape.meter(), "the meter of a metered VM");
            meter.checkCollectionLength(capacity);
            if (capacity <= maximumEntries()) {
                meter.chargeWork((long) capacity * shape.columnCount());
                meter.allocate(creationBytes(shape, capacity));
            }
        }
        return create(shape, capacity);
    }

    /// Returns a new immortal empty map of shape `shape` (design 2.4): the storage of `[:]`, one per entry
    /// layout per installed unit. It is an empty constant ([#isEmptyConstant()]).
    public static MapStorage createEmpty(ColumnShape shape) {
        var columns = Columns.allocate(shape, 0);
        var storage = new MapStorage(shape, columns, 0, emptyIndex(0), 1);
        storage.makeEmptyConstant();
        return storage;
    }

    /// Returns the maximum number of entries: [#MAXIMUM_ENTRIES], or the smaller one a test set through
    /// [RuntimeHooks]. For the runtime: a save holding a larger map is malformed (milestone 7 design V2).
    public static int maximumEntries() {
        return RuntimeHooks.maximumMapEntries(MAXIMUM_ENTRIES);
    }

    /// Returns an index of the size `capacity` entries need, every slot empty: `2 × cap(length)` slots for a
    /// metered map's `cap(length)`, which is a power of two.
    private static int[] emptyIndex(int capacity) {
        return emptyIndexOf(indexSize(capacity));
    }

    /// Returns the smallest power of two at least twice `capacity`.
    private static int indexSize(int capacity) {
        var size = 1;
        while (size < (long) capacity * GROWTH_FACTOR) {
            size *= GROWTH_FACTOR;
        }
        return size;
    }

    /// Returns the bytes of an `int[]` of `length` elements, as the allocation budget charges an array: an index
    /// of `length` slots, or the scratch of a build of `length` entries.
    private static long arrayBytes(int length) {
        return Meter.ARRAY_BYTES + (long) Meter.INT_BYTES * length;
    }

    /// Returns an index of `size` slots, every slot empty.
    private static int[] emptyIndexOf(int size) {
        RuntimeHooks.reach(RuntimeHooks.ALLOCATION);
        RuntimeHooks.reach(RuntimeHooks.MAP_INDEX_ALLOCATION, arrayBytes(size));
        var slots = new int[size];
        Arrays.fill(slots, EMPTY_SLOT);
        return slots;
    }

    /// Returns the number of entries, removed ones excepted: the map's length.
    @Override
    public int length() {
        return length;
    }

    /// Returns the number of entries, removed ones included: iteration walks entries 0 to this, skipping removed
    /// ones, and an insertion writes the new entry here.
    @Override
    public int entryCount() {
        return entryCount;
    }

    /// Returns the tag column `column`, whose entries are read with their sign masked (design 5.1).
    public byte[] tagColumn(int column) {
        return columns.tag(column);
    }

    public boolean[] boolColumn(int column) {
        return columns.bool(column);
    }

    public int[] intColumn(int column) {
        return columns.integer(column);
    }

    public float[] floatColumn(int column) {
        return columns.floating(column);
    }

    public long[] longColumn(int column) {
        return columns.longInteger(column);
    }

    @Override
    public @Nullable Object[] referenceColumn(int column) {
        return columns.reference(column);
    }

    /// Returns whether each entry was removed; generated code only reads it (design 8.3).
    public boolean[] removedColumn() {
        return removed;
    }

    /// Returns each entry's key hash; generated code only reads it (design 8.3).
    public int[] hashColumn() {
        return hashes;
    }

    /// Returns the index: the entry number of each slot, `-1` for an empty one; generated code only reads it
    /// (design 8.3).
    public int[] indexColumn() {
        return index;
    }

    /// Returns the slot a key of hash `hash` is looked for first: the hash, its high bits mixed into its low
    /// ones, modulo the index's size.
    public int firstSlot(int hash) {
        return firstSlotIn(index, hash);
    }

    /// Returns the slot probed after `slot`: the next one, the last followed by the first.
    public int nextSlot(int slot) {
        return nextSlotIn(index, slot);
    }

    private static int firstSlotIn(int[] index, int hash) {
        return (hash ^ (hash >>> HASH_SPREAD_SHIFT)) & (index.length - 1);
    }

    private static int nextSlotIn(int[] index, int slot) {
        return (slot + 1) & (index.length - 1);
    }

    /// Returns a new index for `count` entries of a map being loaded, every slot empty: the size a map of that
    /// capacity has. For the runtime, with [#indexLoadedKeys(int[], int[], int, KeyEquality, ProbeBudget)].
    public static int[] loadingIndex(int count) {
        return emptyIndex(count);
    }

    /// Writes into `index`, from [#loadingIndex(int)], the slot of each of the `count` entries whose key hashes
    /// are `hashes`, in entry order, with this class's probe sequence (milestone 7 design V9): the index of a map
    /// rebuilt from saved keys. Each probe costs `budget` one unit, and `keys` charges it the key units it
    /// compares, so that keys chosen to collide exhaust it instead of costing quadratic time. For the runtime.
    ///
    /// @return [#KEYS_INDEXED] once every entry has its slot; the number of the first entry whose key equals an
    ///     earlier entry's; or [#BUDGET_EXHAUSTED], the index then incomplete
    public static int indexLoadedKeys(int[] index, int[] hashes, int count, KeyEquality keys, ProbeBudget budget) {
        return indexLoadedKeys(index, hashes, 0, count, keys, budget);
    }

    /// Writes into `index` the slot of each entry from `from` to `count`, as
    /// [#indexLoadedKeys(int[], int[], int, KeyEquality, ProbeBudget)] does for every entry: so that a load that
    /// leaves out an entry whose key repeats one goes on with the next. For the runtime.
    ///
    /// @return [#KEYS_INDEXED] once every entry from `from` has its slot; the number of the first entry whose key
    ///     equals an earlier entry's; or [#BUDGET_EXHAUSTED], the index then incomplete
    public static int indexLoadedKeys(
            int[] index, int[] hashes, int from, int count, KeyEquality keys, ProbeBudget budget) {
        for (var entry = from; entry < count; entry++) {
            var outcome = indexLoadedKey(index, hashes, entry, keys, budget);
            if (outcome != KEYS_INDEXED) {
                return outcome;
            }
        }
        return KEYS_INDEXED;
    }

    private static int indexLoadedKey(int[] index, int[] hashes, int entry, KeyEquality keys, ProbeBudget budget) {
        var hash = hashes[entry];
        var slot = firstSlotIn(index, hash);
        while (budget.charge(1)) {
            var existing = index[slot];
            if (existing == EMPTY_SLOT) {
                index[slot] = entry;
                return KEYS_INDEXED;
            }
            if (hashes[existing] == hash && keys.equalKeys(existing, entry, budget)) {
                return entry;
            }
            slot = nextSlotIn(index, slot);
        }
        return BUDGET_EXHAUSTED;
    }

    /// Returns `entry` if it is an entry, the result of a lookup that found its key; traps with `key not found`
    /// for `-1`, the result of a lookup that did not.
    public int checkFound(int entry) {
        if (entry < 0) {
            throw Traps.keyNotFound();
        }
        return entry;
    }

    @Override
    public boolean isLive(int entry) {
        return !removed[entry];
    }

    /// Returns whether a change must detach the storage first: whether another counted reference holds it, or a
    /// loan does, in which case [#detach()] traps (design 2.4, 3.1 rule 5).
    public boolean isShared() {
        return shared();
    }

    /// Returns a copy of this map, held once, with the same capacity, entries and order (design 2.4): each
    /// counted object of a live entry is retained for the copy (R6). This map keeps its holders: the caller
    /// stores the copy in the place being changed, then releases this map (R8). Traps with `collection is
    /// borrowed`, before anything changes, if the map is lent (3.1 rule 5).
    public MapStorage detach() {
        requireNotLent();
        return copy();
    }

    /// Checks that `storage`, held by a place that a store is about to overwrite, may be replaced (design 5.4
    /// rule 3): traps with `collection is borrowed` if it is lent, or with `collection modified during iteration`
    /// if it is pinned, before the store changes anything. Does nothing for `null`, an unused sum-type slot.
    public static void requireReplaceable(@Nullable MapStorage storage) {
        if (storage != null) {
            storage.requireUnpinned();
        }
    }

    @Override
    MapStorage copy() {
        RuntimeHooks.reach(RuntimeHooks.COPY);
        var meter = shape().meter();
        if (meter != null) {
            meter.chargeWork((long) length * shape().columnCount());
            meter.allocate(creationBytes(shape(), length));
            meter.grow(sizeBytes());
        }
        var copy = unretainedCopy();
        copy.retainCountedEntries(copy.columns, copy.entryCount);
        return copy;
    }

    @Override
    MapStorage unretainedCopy() {
        if (shape().meter() != null) {
            return compactedCopy(cap(length), entryOrder(length));
        }
        var copiedColumns = Columns.allocate(shape(), capacity);
        var copy = new MapStorage(shape(), copiedColumns, capacity, emptyIndexOf(index.length), 1);
        columns.copyInto(copiedColumns, entryCount);
        System.arraycopy(hashes, 0, copy.hashes, 0, entryCount);
        System.arraycopy(removed, 0, copy.removed, 0, entryCount);
        System.arraycopy(index, 0, copy.index, 0, index.length);
        copy.entryCount = entryCount;
        copy.length = length;
        return copy;
    }

    /// Returns a metered VM's copy of this map with `copiedCapacity` entries, at least the length (milestone 8
    /// design AL1): the live entries in order, without the removed ones, and the index of `2 × cap(length)` slots
    /// they build (EB5), which lists its entries in `order`, at least the length.
    private MapStorage compactedCopy(int copiedCapacity, int[] order) {
        var copy = new MapStorage(
                shape(), Columns.allocate(shape(), copiedCapacity), copiedCapacity, emptyIndex(cap(length)), 1);
        copyLiveEntriesInto(copy);
        copy.indexEntriesInOrder(order);
        return copy;
    }

    /// Copies the live entries, in order, to the first entries of `target`, which has none and room for them.
    private void copyLiveEntriesInto(MapStorage target) {
        var live = 0;
        for (var entry = 0; entry < entryCount; entry++) {
            if (!removed[entry]) {
                columns.copyEntryInto(target.columns, entry, live);
                target.hashes[live] = hashes[entry];
                live++;
            }
        }
        target.entryCount = live;
        target.length = live;
    }

    /// Makes room for a new entry of key hash `hash`, without changing what a reader sees: compacts the entries
    /// if they are full and at least half are removed, or if they are full at the maximum capacity and any is
    /// removed, grows them if they are full otherwise, and records the hash of entry [#entryCount()], which no
    /// probe reaches yet. Generated code then writes the key's and the value's columns at that entry and publishes
    /// it with [#appendEntry()] (design 4.4). Traps before any change with `collection is borrowed` if the map is
    /// lent, `collection modified during iteration` if it is pinned, and `collection too large` if it has the
    /// maximum number of entries already.
    public void reserveEntry(int hash) {
        requireUnpinned();
        if (entryCount == capacity) {
            if (worthCompacting()) {
                compact();
            } else {
                grow();
            }
        }
        hashes[entryCount] = hash;
    }

    /// Returns whether full entries are compacted rather than grown: when at least half are removed, or when the
    /// capacity cannot grow and some are, since the map holds fewer than the maximum number of entries then.
    private boolean worthCompacting() {
        var removedCount = entryCount - length;
        if (removedCount == 0) {
            return false;
        }
        return removedCount * GROWTH_FACTOR >= entryCount || capacity >= maximumEntries();
    }

    /// Moves the live entries down over the removed ones, keeping their order, and rebuilds the index, of
    /// `2 × cap(length)` slots for a metered map, whose old index, as long, serves as the build's scratch. Only the
    /// new index is allocated, before anything changes (R8).
    private void compact() {
        var rebuilt = shape().meter() == null ? emptyIndex(capacity) : emptyIndex(cap(length));
        var order = shape().meter() == null ? null : index;
        var live = 0;
        for (var entry = 0; entry < entryCount; entry++) {
            if (!removed[entry]) {
                if (entry != live) {
                    columns.moveEntry(entry, live);
                    hashes[live] = hashes[entry];
                }
                live++;
            }
        }
        columns.neutraliseRange(live, entryCount);
        Arrays.fill(hashes, live, entryCount, 0);
        Arrays.fill(removed, 0, entryCount, false);
        entryCount = live;
        index = rebuilt;
        if (order == null) {
            indexEntries();
        } else {
            indexEntriesInOrder(order);
        }
    }

    /// Replaces the entries and the index with new ones of the next capacity: 8 when smaller, otherwise twice the
    /// capacity, at most the maximum; traps with `collection too large` if the capacity is the maximum already.
    /// A metered map keeps its index, whose size follows its length and whose entry numbers do not change.
    /// Everything is allocated before anything changes (R8).
    private void grow() {
        var maximum = maximumEntries();
        if (capacity >= maximum) {
            throw Traps.collectionTooLarge();
        }
        var doubled = capacity < FIRST_CAPACITY ? FIRST_CAPACITY : (long) capacity * GROWTH_FACTOR;
        var grownCapacity = (int) Math.min(doubled, maximum);
        var grownColumns = Columns.allocate(shape(), grownCapacity);
        RuntimeHooks.reach(RuntimeHooks.ALLOCATION);
        var grownHashes = new int[grownCapacity];
        var grownRemoved = new boolean[grownCapacity];
        var grownIndex = shape().meter() == null ? emptyIndex(grownCapacity) : null;
        columns.copyInto(grownColumns, entryCount);
        System.arraycopy(hashes, 0, grownHashes, 0, entryCount);
        System.arraycopy(removed, 0, grownRemoved, 0, entryCount);
        columns = grownColumns;
        hashes = grownHashes;
        removed = grownRemoved;
        capacity = grownCapacity;
        if (grownIndex != null) {
            index = grownIndex;
            indexEntries();
        }
    }

    /// Writes the slot of each live entry into an unmetered map's index, which is empty, in entry order: removed
    /// entries need no tombstone in a new index.
    private void indexEntries() {
        for (var entry = 0; entry < entryCount; entry++) {
            if (!removed[entry]) {
                index[freeSlot(hashes[entry])] = entry;
            }
        }
    }

    /// Returns the scratch [#indexEntriesInOrder(int[])] lists the `live` entries of a copy in, which its creation's
    /// charge covers; a map that replaces its own index lends the old one as the scratch instead.
    private static int[] entryOrder(int live) {
        RuntimeHooks.reach(RuntimeHooks.ALLOCATION);
        RuntimeHooks.reach(RuntimeHooks.MAP_INDEX_ALLOCATION, arrayBytes(live));
        return new int[live];
    }

    /// Writes the slot of each live entry into a metered map's index, which is new, as inserting them in entry order
    /// with [#insertInOrder(int)] places them (milestone 8 design EB5), in time linear in the index's size and the
    /// entries whatever the keys, so that the work stays within the `3 × cap / 16` steps a rebuild is charged:
    /// inserting them one by one walks a cluster once per entry, quadratic in the length for keys chosen to
    /// collide. It counts the live entries of each first slot in the index, finds how many entries the clusters
    /// that reach the last slot wrap into the first ones ([#wrappedEntries()]), lists the live entries in `order`
    /// (the map's old index, or [#entryOrder(int)] for a copy: at least one place per live entry, its contents
    /// overwritten) grouped by first slot and in entry order within one,
    /// and lays them out from the slot after the wrapped ones, each at its first slot or right after the one
    /// before.
    private void indexEntriesInOrder(int[] order) {
        Arrays.fill(index, 0);
        for (var entry = 0; entry < entryCount; entry++) {
            if (!removed[entry]) {
                index[firstSlot(hashes[entry])]++;
            }
        }
        var wrapped = wrappedEntries();
        var live = 0;
        for (var slot = 0; slot < index.length; slot++) {
            var count = index[slot];
            index[slot] = live;
            live += count;
        }
        for (var entry = 0; entry < entryCount; entry++) {
            if (!removed[entry]) {
                order[index[firstSlot(hashes[entry])]++] = entry;
            }
        }
        Arrays.fill(index, EMPTY_SLOT);
        var next = wrapped;
        for (var position = 0; position < live; position++) {
            var entry = order[position];
            var slot = Math.max(firstSlot(hashes[entry]), next);
            index[slot & (index.length - 1)] = entry;
            next = slot + 1;
        }
        RuntimeHooks.reach(RuntimeHooks.MAP_INDEX_WORK, (long) SLOT_PASSES * index.length + 2L * entryCount + live);
    }

    /// Returns how many entries the clusters that reach the last slot of a metered map's index place in its first
    /// slots, the index holding the number of live entries of each first slot: laid out from slot 0 without
    /// wrapping, each first slot's entries from that slot or right after the ones before, the entries end that
    /// many slots past the last. The true layout has an empty slot, since the index has at least twice as many
    /// slots as entries; from there on, the layout from slot 0 is the true one, so what passes the last slot is
    /// too.
    private int wrappedEntries() {
        var next = 0;
        for (var slot = 0; slot < index.length; slot++) {
            var count = index[slot];
            if (count > 0) {
                next = Math.max(slot, next) + count;
            }
        }
        return Math.max(0, next - index.length);
    }

    /// Writes the slot of `entry`, newer than every entry the index holds, into a metered map's index (milestone 8
    /// design EB5), so that each cluster keeps its entries ordered by first slot, and by entry number for one first
    /// slot (Robin Hood hashing with linear probing): it passes every entry that is as far from its first slot as
    /// `entry` would be there, or farther, takes the slot of the first one that is nearer, or the empty slot that
    /// ends the cluster, and moves each later entry of the cluster one slot on. It touches the slots from the
    /// first one `entry` probes to the empty one, those the lookup that found the key absent probed.
    private void insertInOrder(int entry) {
        var slot = firstSlot(hashes[entry]);
        var distance = 0;
        while (index[slot] != EMPTY_SLOT && distanceFromFirstSlot(slot) >= distance) {
            slot = nextSlot(slot);
            distance++;
        }
        var moving = entry;
        while (moving != EMPTY_SLOT) {
            var displaced = index[slot];
            index[slot] = moving;
            moving = displaced;
            slot = nextSlot(slot);
        }
    }

    /// Returns how many slots the entry at `slot`, a taken slot, lies after the first slot its key probes.
    private int distanceFromFirstSlot(int slot) {
        return (slot - firstSlot(hashes[index[slot]])) & (index.length - 1);
    }

    /// Returns the first empty slot a key of hash `hash` probes; there always is one, since the index has at
    /// least twice as many slots as there are entries.
    private int freeSlot(int hash) {
        var slot = firstSlot(hash);
        while (index[slot] != EMPTY_SLOT) {
            slot = nextSlot(slot);
        }
        return slot;
    }

    /// Publishes the first `count` entries of a map a load built (milestone 7 design V9, plan refinement 5): their
    /// columns and hashes written, and `loadedIndex`, from [#loadingIndex(int)] for this map's capacity, holding
    /// the slot of each, as [#indexLoadedKeys(int[], int[], int, KeyEquality, ProbeBudget)] wrote it. A metered map
    /// then rebuilds its index at `2 × cap(count)` slots, in entry order (milestone 8 design EB5), with
    /// `loadedIndex` as the build's scratch. For the runtime.
    ///
    /// @throws IllegalArgumentException if `count` is above the capacity or the index is not of the capacity's size
    public void publishLoadedEntries(int[] loadedIndex, int count) {
        if (count > capacity || loadedIndex.length != indexSize(capacity)) {
            throw new IllegalArgumentException("a loaded index that does not fit the map's capacity");
        }
        if (shape().meter() == null) {
            index = loadedIndex;
            entryCount = count;
            length = count;
            return;
        }
        index = emptyIndex(cap(count));
        entryCount = count;
        length = count;
        indexEntriesInOrder(loadedIndex);
    }

    /// Publishes the entry generated code wrote at entry [#entryCount()], after [#reserveEntry(int)]: its index
    /// slot is written, then the counts raised.
    public void appendEntry() {
        index[freeSlot(hashes[entryCount])] = entryCount;
        entryCount++;
        length++;
    }

    /// Removes entry `entry`, which a lookup found, or does nothing but the checks for `-1`, a key the map does
    /// not hold. It traps first, before any change, with `collection is borrowed` if the map is lent and
    /// `collection modified during iteration` if it is pinned, whether or not the key is present (design 3.1
    /// rule 3). The entry is marked removed and made neutral, its index slot staying as a tombstone. The
    /// counted objects its value held are not released: they move to the owned value `remove` returns, which
    /// generated code read before the call (plan refinement 13).
    public void removeEntry(int entry) {
        requireUnpinned();
        if (entry < 0) {
            return;
        }
        removed[entry] = true;
        columns.neutralise(entry);
        hashes[entry] = 0;
        length--;
    }

    /// The metered twin of [#appendEntry()] (milestone 8 design MT6, VS2, EB5): when the new length changes
    /// `cap(length)`, charges the index's rebuild, its work and the bytes of the new index; adds the new entry's
    /// row and strings, its key's and its value's, to the VM's size; traps with `execution budget exceeded`,
    /// `allocation budget exceeded` or `vm size exceeded` before the entry is published if they do not fit; then
    /// rebuilds the index if its size changes, the old index serving as the build's scratch, and publishes the
    /// entry in its cluster's order.
    public void appendEntryMetered() {
        var rebuilds = cap(length + 1) != cap(length);
        var meter = meter();
        try {
            meter.checkCollectionLength(length + 1L);
            if (rebuilds) {
                meter.chargeWork(REBUILD_UNITS_PER_SLOT * cap(length + 1));
            }
            meter.allocate(rowsBytes(Meter.ROWS_PER_ADDITION) + (rebuilds ? rebuiltIndexBytes(length + 1) : 0));
            meter.grow(entryBytes(entryCount));
        } catch (ScriptTrap trap) {
            // No reader and no release would reach the entry beyond the entry count: the trap changes nothing.
            releaseCountedEntries(columns, entryCount, entryCount + 1);
            columns.neutralise(entryCount);
            throw trap;
        }
        if (rebuilds) {
            var old = index;
            index = emptyIndex(cap(length + 1));
            indexEntriesInOrder(old);
        }
        insertInOrder(entryCount);
        entryCount++;
        length++;
    }

    /// The metered twin of [#removeEntry(int)] (milestone 8 design EB5): charges the work on the index, and the
    /// bytes of a new index when the new length changes `cap(length)`, then removes the entry, deleting its slot by
    /// backward shift, or rebuilding the index, the old one serving as the build's scratch, and takes the entry's
    /// row and strings from the VM's size. The shift moves the entries after the slot that do not lie at their
    /// first slot, which it charges: the lookup that found the entry charged the probes up to its slot.
    public void removeEntryMetered(int entry) {
        requireUnpinned();
        if (entry < 0) {
            return;
        }
        var meter = meter();
        var bytes = entryBytes(entry);
        var slot = slotOf(entry);
        var rebuilds = cap(length - 1) != cap(length);
        meter.chargeWork(rebuilds ? REBUILD_UNITS_PER_SLOT * cap(length - 1) : shiftedAfter(slot));
        meter.allocate(rowsBytes(Meter.ROWS_PER_REMOVAL) + (rebuilds ? rebuiltIndexBytes(length - 1) : 0));
        var rebuilt = rebuilds ? emptyIndex(cap(length - 1)) : null;
        removeEntry(entry);
        if (rebuilt == null) {
            deleteSlot(slot);
        } else {
            var old = index;
            index = rebuilt;
            indexEntriesInOrder(old);
        }
        meter.shrink(bytes);
        shrinkIfSparse();
    }

    /// Returns the bytes of the index a metered map of `newLength` entries has, `2 × cap(newLength)` slots, which
    /// the addition or the removal that makes it rebuild charges to the allocation budget (milestone 8 design AL2):
    /// a function of the length alone, so that a restored VM is charged as the never-saved one.
    private static long rebuiltIndexBytes(int newLength) {
        return arrayBytes(indexSize(cap(newLength)));
    }

    /// Compacts a metered VM's map into entries of half the capacity when a removal left at most a quarter of it
    /// used, above the first capacity (milestone 8 design AL1): its live entries in order, and the index they build
    /// (EB5), its old index serving as the build's scratch; the removals that led here prepaid the allocation
    /// (AL3).
    private void shrinkIfSparse() {
        if (capacity > FIRST_CAPACITY && length <= capacity / SPARSE_FRACTION) {
            var shrunk = compactedCopy(capacity / GROWTH_FACTOR, index);
            columns = shrunk.columns;
            hashes = shrunk.hashes;
            removed = shrunk.removed;
            index = shrunk.index;
            entryCount = shrunk.entryCount;
            capacity = shrunk.capacity;
        }
    }

    /// Returns the slot of `entry`, a live entry.
    private int slotOf(int entry) {
        var slot = firstSlot(hashes[entry]);
        while (index[slot] != entry) {
            slot = nextSlot(slot);
        }
        return slot;
    }

    /// Returns how many entries follow `slot` in its cluster without lying at their first slot: those
    /// [#deleteSlot(int)] moves back once `slot` is emptied.
    private int shiftedAfter(int slot) {
        var shifted = 0;
        var next = nextSlot(slot);
        while (index[next] != EMPTY_SLOT && distanceFromFirstSlot(next) > 0) {
            shifted++;
            next = nextSlot(next);
        }
        return shifted;
    }

    /// Empties `hole`, the slot of a removed entry of a metered map, by backward shift (Robin Hood deletion): each
    /// later entry of the cluster moves back one slot, until an empty slot or an entry at its first slot, which no
    /// later entry passed. The order [#insertInOrder(int)] keeps holds, so the index is the one its other keys
    /// build when inserted in entry order.
    private void deleteSlot(int hole) {
        var empty = hole;
        var next = nextSlot(hole);
        while (index[next] != EMPTY_SLOT && distanceFromFirstSlot(next) > 0) {
            index[empty] = index[next];
            empty = next;
            next = nextSlot(next);
        }
        index[empty] = EMPTY_SLOT;
    }

    /// Stores `value` at entry `entry` of `column`, a reference column of `storage`, in a metered VM (design VS2):
    /// the metered twin of the array store. A published entry's store replaces what the old and the new reference
    /// count in the VM's size ([Meter#referenceBytes(Object)]: a string, a frozen copy), trapping with `vm size
    /// exceeded` before the store if they do not fit; an entry being written beyond the entry count is counted when
    /// it is published.
    public static void storeReference(
            @Nullable Object[] column, int entry, @Nullable Object value, MapStorage storage) {
        storage.meter().change(referenceChange(column, entry, value, storage));
        column[entry] = value;
    }

    /// Returns the change of the VM's size that storing `value` at entry `entry` of `column`, a reference column of
    /// `storage`, makes in a metered VM (design VS2): what the new reference counts less what the old one counts
    /// for a published entry, 0 for an entry being written beyond the entry count, which is counted when it is
    /// published. Generated code sums the changes of a store of several scalars and checks them once, before its
    /// first write (design 9).
    public static long referenceChange(
            @Nullable Object[] column, int entry, @Nullable Object value, MapStorage storage) {
        return entry < storage.entryCount ? Meter.referenceBytes(value) - Meter.referenceBytes(column[entry]) : 0;
    }

    /// Removes every entry, releasing the counted objects they held (R6), without shrinking the capacity. The
    /// counts become 0 and the index empty first, so that an `Error` in a release leaves the remaining entries
    /// beyond the entry count, where neither a count nor a lookup reaches them: counts too high, never too low
    /// (R8).
    public void clear() {
        requireUnpinned();
        var meter = shape().meter();
        if (meter != null) {
            meter.allocate(rowsBytes(Meter.ROWS_PER_CLEAR));
        }
        var emptied = meter == null ? null : emptyIndex(FIRST_CAPACITY);
        if (meter != null) {
            meter.shrink(sizeBytes() - shape().headerBytes());
        }
        var oldCount = entryCount;
        entryCount = 0;
        length = 0;
        if (emptied == null) {
            Arrays.fill(index, EMPTY_SLOT);
        } else {
            index = emptied;
        }
        releaseCountedEntries(columns, oldCount);
        columns.neutraliseRange(0, oldCount);
        Arrays.fill(hashes, 0, oldCount, 0);
        Arrays.fill(removed, 0, oldCount, false);
        if (meter != null && (long) capacity * shape().rowBytes() > Meter.KEPT_COLUMN_BYTES) {
            // A metered VM keeps no capacity its state cannot count, small columns excepted (design AL1).
            columns = shape().emptyColumns();
            hashes = new int[0];
            removed = new boolean[0];
            capacity = 0;
        }
    }

    /// Retains `storage`, which a store is about to put into a counted reference (R1), and returns what to store:
    /// `storage` itself, one holder more, or `null` for `null`. An immortal map is returned unchanged; a retain
    /// that would bring `holders` to [Integer#MAX_VALUE] makes the map immortal (R7). A pinned map never gains a
    /// second holder: the retain returns a copy of it, held once, whose pinned entries are copied in turn (R1,
    /// R6).
    public static @Nullable MapStorage retain(@Nullable MapStorage storage) {
        RuntimeHooks.reach(RuntimeHooks.RETAIN);
        if (storage == null) {
            return null;
        }
        if (storage.pins() > 0) {
            return storage.copy();
        }
        storage.addHolder();
        return storage;
    }

    /// Releases `storage`, a counted reference that is dropped (R4, R5, R6), and returns `null`, which
    /// generated code stores into the reference's slot. A map whose `holders` reaches 0 releases the counted
    /// objects of its entries in turn. An immortal map, and `null`, are left as they are.
    public static @Nullable MapStorage release(@Nullable MapStorage storage) {
        RuntimeHooks.reach(RuntimeHooks.RELEASE);
        if (storage != null) {
            storage.removeHolder();
        }
        return null;
    }

    /// Returns the number of entries each column has room for.
    public int capacity() {
        return capacity;
    }

    /// Makes every entry beyond the entry count neutral: those of an entry an `Error` left written but
    /// unpublished (R8), and those a `clear` interrupted by an `Error` left behind. Called by the recount, after
    /// it counted the references of the published entries only.
    @Override
    public void neutraliseBeyondLength() {
        columns.neutraliseRange(entryCount, capacity);
        Arrays.fill(hashes, entryCount, capacity, 0);
        Arrays.fill(removed, entryCount, capacity, false);
    }
}
