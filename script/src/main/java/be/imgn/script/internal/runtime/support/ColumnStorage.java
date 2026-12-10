package be.imgn.script.internal.runtime.support;

import org.jspecify.annotations.Nullable;

/// The storage of an array or a list (milestone 5 design 4.2): structure-of-arrays columns ([Columns]) described by
/// a [ColumnShape], a length and a capacity, and the counters of value semantics (design 2.3).
///
/// - **holders** is the exact number of counted references to the storage (design 2.3); a change in place needs it to
///   be at most 1, otherwise the place detaches its own copy first (design 2.4).
/// - **pins** and **lends** count the running `for var` loops and loans that hold it (design 3.2). Every method that
///   changes the length traps before any change while either is above 0 (`collection is borrowed` first, then
///   `collection modified during iteration`), and so does [#requireReplaceable(ColumnStorage)] before a store
///   replaces it.
/// - **immortal** storages (R7: an installation's empty storages, and one saturated by retains) keep `holders` at
///   [Integer#MAX_VALUE], so that every change detaches them, and retains and releases leave them as they are.
/// - **version** is read and advanced only by the test-only borrow checker ([BorrowChecks]).
/// - **next** links the storages a release reaching 0 holders still has to walk (R6), so that releasing nested data
///   neither recurses nor allocates. It is an [Object], so that one work list can chain every storage class.
///
/// Every method follows R8's order: it allocates everything before it changes anything, and a new element's columns
/// are written by generated code before the call that publishes it. Entries beyond the length hold neutral values
/// (design 4.1), except for the primitive columns after [#clear()], which are never read.
///
/// The methods generated code calls are on the allowlist; the other public methods are for the runtime (the
/// recount, the host entries and the loader), which generated code cannot call.
public final class ColumnStorage {

    /// The largest length and capacity: the largest array the JVM allocates (design 4.3).
    static final int MAXIMUM_LENGTH = Integer.MAX_VALUE - 8;

    /// The capacity a list grows to when it is smaller.
    private static final int FIRST_CAPACITY = 8;

    /// How many times larger a full list grows.
    private static final int GROWTH_FACTOR = 2;

    /// The holders of an immortal storage (R7).
    private static final int IMMORTAL_HOLDERS = Integer.MAX_VALUE;

    private final ColumnShape shape;
    private Columns columns;
    private int length;
    private int capacity;
    private int holders;
    private int pins;
    private int lends;
    private boolean immortal;
    private int version;
    private @Nullable Object next;

    private ColumnStorage(ColumnShape shape, Columns columns, int length, int capacity, int holders) {
        this.shape = shape;
        this.columns = columns;
        this.length = length;
        this.capacity = capacity;
        this.holders = holders;
    }

    /// Returns a new storage of shape `shape` with `length` neutral elements and exactly that capacity, held once:
    /// the owned value of a literal or `filled`, whose elements generated code writes before storing it anywhere.
    public static ColumnStorage create(ColumnShape shape, int length) {
        var columns = Columns.allocate(shape, length);
        return new ColumnStorage(shape, columns, length, length, 1);
    }

    /// Returns a new immortal empty storage of shape `shape` (design 2.4): the storage of an empty literal, one per
    /// element layout per installed unit.
    public static ColumnStorage createEmpty(ColumnShape shape) {
        var columns = Columns.allocate(shape, 0);
        var storage = new ColumnStorage(shape, columns, 0, 0, IMMORTAL_HOLDERS);
        storage.immortal = true;
        return storage;
    }

    /// Returns the number of elements.
    public int length() {
        return length;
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

    public @Nullable Object[] referenceColumn(int column) {
        return columns.reference(column);
    }

    /// Returns `index` if it names an element, `0 <= index < length`; traps with `index out of bounds` otherwise.
    public int checkIndex(int index) {
        if (index < 0 || index >= length) {
            throw Traps.indexOutOfBounds();
        }
        return index;
    }

    /// Returns `index` if an element can be inserted before it, `0 <= index <= length`; traps with `index out of
    /// bounds` otherwise.
    public int checkInsertIndex(int index) {
        if (index < 0 || index > length) {
            throw Traps.indexOutOfBounds();
        }
        return index;
    }

    /// Returns whether a change must detach the storage first: whether another counted reference holds it, or a
    /// loan does, in which case [#detach()] traps (design 2.4, 3.1 rule 5).
    public boolean isShared() {
        return holders > 1 || lends > 0;
    }

    /// Returns a copy of this storage, held once, with the same capacity (design 2.4): each collection entry is
    /// retained for the copy (R6). This storage keeps its holders: the caller stores the copy in the place being
    /// changed, then releases this storage (R8). Traps with `collection is borrowed`, before anything changes, if
    /// the storage is lent (3.1 rule 5).
    public ColumnStorage detach() {
        if (lends > 0) {
            throw Traps.collectionBorrowed();
        }
        return copy();
    }

    /// Traps with `collection is borrowed` if the storage is lent, or with `collection modified during iteration`
    /// if it is pinned (design 3.1 rules 3 and 5), before a change of its length or its replacement.
    private void requireUnpinned() {
        if (lends > 0) {
            throw Traps.collectionBorrowed();
        }
        if (pins > 0) {
            throw Traps.collectionModifiedDuringIteration();
        }
    }

    /// Checks that `storage`, held by a place that a store is about to overwrite, may be replaced (design 5.4 rule
    /// 3): traps with `collection is borrowed` if it is lent, or with `collection modified during iteration` if it
    /// is pinned, before the store changes anything. Does nothing for `null`, an unused sum-type slot.
    public static void requireReplaceable(@Nullable ColumnStorage storage) {
        if (storage != null) {
            storage.requireUnpinned();
        }
    }

    /// Returns a copy of this storage, held once, with the same capacity, each collection entry retained for it.
    private ColumnStorage copy() {
        RuntimeHooks.reach(RuntimeHooks.COPY);
        var copiedColumns = Columns.allocate(shape, capacity);
        var copy = new ColumnStorage(shape, copiedColumns, length, capacity, 1);
        columns.copyInto(copiedColumns, length);
        retainCollectionEntries(copiedColumns);
        return copy;
    }

    /// Retains each collection entry of the first `length` entries of `copiedColumns`, a copy of this storage's, and
    /// stores what the retain returns.
    private void retainCollectionEntries(Columns copiedColumns) {
        for (var index = 0; index < shape.collectionColumnCount(); index++) {
            var column = copiedColumns.reference(shape.collectionColumn(index));
            for (var entry = 0; entry < length; entry++) {
                column[entry] = retain((ColumnStorage) column[entry]);
            }
        }
    }

    /// Makes room for one more element, growing the storage if it is full, without changing what a reader sees:
    /// generated code then writes the element's columns at entry `length`, and publishes it with [#appendSlot()] or
    /// [#insertSlot(int)] (design 4.3).
    public void reserveSlot() {
        requireUnpinned();
        if (length == capacity) {
            grow();
        }
    }

    /// Replaces the columns with new ones of the next capacity: 8 when smaller, otherwise twice the capacity, at most
    /// the maximum length. Everything is allocated before the columns are replaced (R8).
    private void grow() {
        var doubled = (long) capacity * GROWTH_FACTOR;
        var grownCapacity = capacity < FIRST_CAPACITY ? FIRST_CAPACITY : (int) Math.min(doubled, MAXIMUM_LENGTH);
        var grown = Columns.allocate(shape, grownCapacity);
        columns.copyInto(grown, length);
        columns = grown;
        capacity = grownCapacity;
    }

    /// Publishes the element generated code wrote at entry `length`, after [#reserveSlot()], as the last element.
    public void appendSlot() {
        length++;
    }

    /// Publishes the element generated code wrote at entry `length`, after [#reserveSlot()], as element `index`,
    /// checked by [#checkInsertIndex(int)]: the elements from `index` move up by one.
    public void insertSlot(int index) {
        requireUnpinned();
        columns.insertLastAt(index, length);
        length++;
    }

    /// Removes element `index`, moving the later ones down by one; traps with `index out of bounds` before any
    /// change unless `0 <= index < length`. The collections the element held are not released: they move to the
    /// owned value the removal returns, which generated code read before the call (plan refinement 13).
    public void removeAt(int index) {
        requireUnpinned();
        checkIndex(index);
        columns.closeGap(index, length);
        length--;
    }

    /// Removes element `index`, moving the last element into its place; traps with `index out of bounds` before any
    /// change unless `0 <= index < length`. As for [#removeAt(int)], the element's collections move to its result.
    public void swapRemove(int index) {
        requireUnpinned();
        checkIndex(index);
        var last = length - 1;
        if (index != last) {
            columns.moveEntry(last, index);
        }
        columns.neutralise(last);
        length--;
    }

    /// Removes the last element; traps with `index out of bounds` if there is none. As for [#removeAt(int)], the
    /// element's collections move to its result.
    public void removeLast() {
        requireUnpinned();
        if (length == 0) {
            throw Traps.indexOutOfBounds();
        }
        var last = length - 1;
        columns.neutralise(last);
        length = last;
    }

    /// Removes every element, releasing the collections they held (R6), without shrinking the capacity (design 4.3).
    /// The length becomes 0 first, so that an `Error` in a release leaves the remaining entries beyond the length,
    /// where no count includes them: counts too high, never too low (R8).
    public void clear() {
        requireUnpinned();
        var oldLength = length;
        length = 0;
        for (var index = 0; index < shape.collectionColumnCount(); index++) {
            var column = columns.reference(shape.collectionColumn(index));
            for (var entry = 0; entry < oldLength; entry++) {
                var held = (ColumnStorage) column[entry];
                column[entry] = null;
                release(held);
            }
        }
        columns.neutraliseReferences(0, oldLength);
    }

    /// Retains `storage`, which a store is about to put into a counted reference (R1), and returns what to store:
    /// `storage` itself, one holder more, or `null` for `null`. An immortal storage is returned unchanged; a retain
    /// that would bring `holders` to [Integer#MAX_VALUE] makes the storage immortal (R7). A pinned storage never
    /// gains a second holder: the retain returns a copy of it, held once, whose pinned entries are copied in turn
    /// (R1, R6).
    public static @Nullable ColumnStorage retain(@Nullable ColumnStorage storage) {
        RuntimeHooks.reach(RuntimeHooks.RETAIN);
        if (storage == null) {
            return null;
        }
        if (storage.pins > 0) {
            return storage.copy();
        }
        storage.addHolder();
        return storage;
    }

    /// Adds one holder, unless the storage is immortal; the holder that reaches [Integer#MAX_VALUE] makes it
    /// immortal (R7).
    void addHolder() {
        if (immortal) {
            return;
        }
        holders++;
        if (holders == IMMORTAL_HOLDERS) {
            immortal = true;
        }
    }

    /// Releases `storage`, a counted reference that is dropped (R4, R5, R6), and returns `null`, which generated code
    /// stores into the reference's slot. A storage whose `holders` reaches 0 releases its collection entries
    /// in turn. An immortal storage, and `null`, are left as they are.
    public static @Nullable ColumnStorage release(@Nullable ColumnStorage storage) {
        RuntimeHooks.reach(RuntimeHooks.RELEASE);
        if (storage == null || storage.immortal) {
            return null;
        }
        storage.holders--;
        if (storage.holders == 0) {
            releaseContents(storage);
        }
        return null;
    }

    /// Releases the collection entries of `first`, which has no holder left, and of every storage that loses its last
    /// holder that way, through a work list chained by `next`: neither recursion nor allocation, so a chain of any
    /// depth is released (R6). Kept apart from [#release(ColumnStorage)], so that the common release stays small
    /// enough for the JIT to inline.
    private static void releaseContents(ColumnStorage first) {
        @Nullable Object pending = first;
        while (pending instanceof ColumnStorage storage) {
            pending = storage.next;
            storage.next = null;
            pending = storage.releaseEntries(pending);
        }
    }

    /// Removes one holder from each collection entry of this storage, which has no holder left; returns `pending`
    /// with each entry that lost its last holder chained in front of it.
    private @Nullable Object releaseEntries(@Nullable Object pending) {
        var chain = pending;
        for (var index = 0; index < shape.collectionColumnCount(); index++) {
            var column = columns.reference(shape.collectionColumn(index));
            for (var entry = 0; entry < length; entry++) {
                if (column[entry] instanceof ColumnStorage held && !held.immortal) {
                    held.holders--;
                    if (held.holders == 0) {
                        held.next = chain;
                        chain = held;
                    }
                }
            }
        }
        return chain;
    }

    /// Returns the shape of the storage's columns.
    public ColumnShape shape() {
        return shape;
    }

    /// Returns the number of entries of each column.
    public int capacity() {
        return capacity;
    }

    public int holders() {
        return holders;
    }

    public int pins() {
        return pins;
    }

    public int lends() {
        return lends;
    }

    public boolean isImmortal() {
        return immortal;
    }

    /// Sets the counters as the recount found them (design 2.3): `holders` references, no pin and no loan. The
    /// recount never calls it on an immortal storage.
    public void resetCounts(int foundHolders) {
        holders = foundHolders;
        pins = 0;
        lends = 0;
    }

    /// Makes every entry beyond the length neutral: those of an element an `Error` left written but unpublished
    /// (R8). Called by the recount, after it counted the references of the first `length` entries only.
    public void neutraliseBeyondLength() {
        columns.neutraliseRange(length, capacity);
    }

    /// Adds a pin: a `for var` loop whose path passes through the storage began (design 3.2).
    void addPin() {
        pins++;
    }

    void removePin() {
        pins--;
    }

    /// Adds a loan: an operation protected the storage while it is pinned (design 3.2).
    void addLend() {
        lends++;
    }

    void removeLend() {
        lends--;
    }

    int version() {
        return version;
    }

    void advanceVersion() {
        version++;
    }
}
