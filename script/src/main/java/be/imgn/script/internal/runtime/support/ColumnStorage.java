package be.imgn.script.internal.runtime.support;

import static java.util.Objects.requireNonNull;

import be.imgn.script.ScriptTrap;
import java.util.Arrays;
import org.jspecify.annotations.Nullable;

/// The storage of an array or a list (milestone 5 design 4.2): structure-of-arrays columns ([Columns]) described by
/// a [ColumnShape], a length and a capacity, and the counters of value semantics (design 2.3), which [Storage]
/// keeps and describes. Every method that changes the length traps before any change while the storage is pinned or
/// lent, and so does [#requireReplaceable(ColumnStorage)] before a store replaces it.
///
/// Every method follows R8's order: it allocates everything before it changes anything, and a new element's columns
/// are written by generated code before the call that publishes it. Entries beyond the length hold neutral values
/// (design 4.1), except for the primitive columns after [#clear()], which are never read.
///
/// The methods generated code calls are on the allowlist; the other public methods are for the runtime (the
/// recount, the host entries and the loader), which generated code cannot call.
public final class ColumnStorage extends Storage {

    /// The largest length and capacity: the largest array the JVM allocates (design 4.3).
    static final int MAXIMUM_LENGTH = Integer.MAX_VALUE - 8;

    /// How many times larger a full list grows.
    private static final int GROWTH_FACTOR = 2;

    /// A metered VM's list shrinks once at most this fraction of its capacity is used (milestone 8 design AL1).
    private static final int SPARSE_FRACTION = 4;

    private Columns columns;
    private int length;
    private int capacity;

    /// The marks of `removeWhere` (milestone 6 design 4.2): entry `i` is set when element `i` is to be removed, one
    /// `boolean` each rather than a bit, so that the first pass writes each with one store, not a read, change and
    /// write of a word that the next element's mark waits for. Made at the storage's first `removeWhere`, for its
    /// capacity, and made again for a larger capacity; never copied by a detach and never saved. Only
    /// [#removeMarked()] reads it, after a pass that wrote every index's mark.
    private boolean @Nullable [] marks;

    /// The keys of `sortBy` of the kind its last pass wrote (design 4.2), made as [#marks] is: the `i32` keys,
    /// the `f32` keys, the `i64` keys, or the `string` keys, which [#sortByKeys(boolean)] clears once it is done.
    private int @Nullable [] intKeys;

    private float @Nullable [] floatKeys;
    private long @Nullable [] longKeys;

    private @Nullable Object @Nullable [] stringKeys;

    /// Which keys `sortBy`'s last pass wrote: [#intKeys], [#floatKeys], [#longKeys] or [#stringKeys].
    private @Nullable Object writtenKeys;

    private ColumnStorage(ColumnShape shape, Columns columns, int length, int capacity, int holders) {
        super(shape, holders);
        this.columns = columns;
        this.length = length;
        this.capacity = capacity;
    }
    /// Returns a new storage of shape `shape` with `length` neutral elements and exactly that capacity, held once:
    /// the owned value of a literal or `filled`, whose elements generated code writes before storing it anywhere.
    /// Traps with `invalid argument` for a negative length, and with `collection too large` for a length above the
    /// maximum (design 4.3), before allocating anything; in a metered VM, adds its bytes to the VM's size first,
    /// trapping with `vm size exceeded` if they do not fit.
    public static ColumnStorage create(ColumnShape shape, int length) {
        if (length < 0) {
            throw Traps.invalidArgument();
        }
        if (length > maximumLength()) {
            throw Traps.collectionTooLarge();
        }
        var meter = shape.meter();
        if (meter != null) {
            meter.grow(shape.headerBytes() + (long) shape.rowBytes() * length);
        }
        var columns = Columns.allocate(shape, length);
        return new ColumnStorage(shape, columns, length, length, 1);
    }

    /// The metered twin of [#create(ColumnShape, int)] that generated code calls (milestone 8 design 4.3, AL2,
    /// AL7): traps with `collection too large` if the length is above the limits' longest collection, then charges
    /// the new storage's scalars, `length × columns / 16` steps, and its bytes, before creating it. The runtime's
    /// creations, a restore's, are the host's work, not charged.
    public static ColumnStorage createMetered(ColumnShape shape, int length) {
        if (length >= 0) {
            var meter = requireNonNull(shape.meter(), "the meter of a metered VM");
            meter.checkCollectionLength(length);
            if (length <= maximumLength()) {
                meter.chargeWork((long) length * shape.columnCount());
                meter.allocate(creationBytes(shape, length));
            }
        }
        return create(shape, length);
    }

    /// Returns a new immortal empty storage of shape `shape` (design 2.4): the storage of an empty literal, one
    /// per element layout per installed unit. It is an empty constant ([#isEmptyConstant()]).
    public static ColumnStorage createEmpty(ColumnShape shape) {
        var columns = Columns.allocate(shape, 0);
        var storage = new ColumnStorage(shape, columns, 0, 0, 1);
        storage.makeEmptyConstant();
        return storage;
    }

    /// Returns the storage of a host array (design 6.3): held once, by its VM, with its permanent pin, of length 0
    /// with empty columns until the host binds its arrays ([#bindHost(int, Object[])]).
    public static ColumnStorage createHostArray(ColumnShape shape) {
        var storage = new ColumnStorage(shape, Columns.allocate(shape, 0), 0, 0, 1);
        storage.addPin();
        return storage;
    }

    /// Makes `arrays`, the host's arrays in layout order, the columns of this host array's storage, and `newLength`
    /// its length and capacity (design 6.2): a host array has no capacity of its own, so a copy of it has exactly
    /// its length. The caller has checked the arrays, the length and that no loop or loan holds the storage.
    public void bindHost(int newLength, Object[] arrays) {
        columns = Columns.wrap(shape(), arrays);
        length = newLength;
        capacity = newLength;
    }

    /// Sets the length and capacity of this host array's storage, whose bound arrays the caller has checked are
    /// long enough (design 6.2).
    public void setHostLength(int newLength) {
        length = newLength;
        capacity = newLength;
    }

    /// Returns the maximum length and capacity: [#MAXIMUM_LENGTH], or the smaller one a test set through
    /// [RuntimeHooks]. For the runtime: a save holding a longer list is malformed (milestone 7 design V2).
    public static int maximumLength() {
        return RuntimeHooks.maximumLength(MAXIMUM_LENGTH);
    }

    /// Returns the number of elements.
    @Override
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

    public long[] longColumn(int column) {
        return columns.longInteger(column);
    }

    @Override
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

    /// Traps with `collection is borrowed` if the storage is lent (3.1 rule 5): the check that resolving a place
    /// through a host array makes in place of a detach, since its VM is its only holder (design 6.3).
    public void checkNotLent() {
        requireNotLent();
    }

    /// Returns whether a change must detach the storage first: whether another counted reference holds it, or a
    /// loan does, in which case [#detach()] traps (design 2.4, 3.1 rule 5).
    public boolean isShared() {
        return shared();
    }

    /// Returns a copy of this storage, held once, with the same capacity (design 2.4): each counted entry is
    /// retained for the copy (R6). This storage keeps its holders: the caller stores the copy in the place
    /// being changed, then releases this storage (R8). Traps with `collection is borrowed`, before anything
    /// changes, if the storage is lent (3.1 rule 5).
    public ColumnStorage detach() {
        requireNotLent();
        return copy();
    }

    /// Checks that `storage`, held by a place that a store is about to overwrite, may be replaced (design 5.4 rule
    /// 3): traps with `collection is borrowed` if it is lent, or with `collection modified during iteration` if it
    /// is pinned, before the store changes anything. Does nothing for `null`, an unused sum-type slot.
    public static void requireReplaceable(@Nullable ColumnStorage storage) {
        if (storage != null) {
            storage.requireUnpinned();
        }
    }

    @Override
    ColumnStorage copy() {
        RuntimeHooks.reach(RuntimeHooks.COPY);
        var meter = shape().meter();
        if (meter != null) {
            meter.chargeWork((long) length * shape().columnCount());
            meter.allocate(creationBytes(shape(), length));
            meter.grow(sizeBytes());
        }
        var copy = unretainedCopy();
        retainCountedEntries(copy.columns, length);
        return copy;
    }

    @Override
    ColumnStorage unretainedCopy() {
        // A metered VM's copy has the capacity its length needs, whatever the source's history (design AL1).
        var copiedCapacity = shape().meter() == null ? capacity : cap(length);
        var copiedColumns = Columns.allocate(shape(), copiedCapacity);
        var copy = new ColumnStorage(shape(), copiedColumns, length, copiedCapacity, 1);
        columns.copyInto(copiedColumns, length);
        return copy;
    }

    /// Makes room for one more element, growing the storage if it is full, without changing what a reader sees:
    /// generated code then writes the element's columns at entry `length`, and publishes it with [#appendSlot()] or
    /// [#insertSlot(int)] (design 4.3). Traps with `collection too large`, before any change, when the storage has
    /// the maximum length already.
    public void reserveSlot() {
        requireUnpinned();
        if (length == capacity) {
            grow();
        }
    }

    /// Replaces the columns with new ones of the next capacity: 8 when smaller, otherwise twice the capacity, at most
    /// the maximum length; traps with `collection too large` if the capacity is the maximum already. Everything is
    /// allocated before the columns are replaced (R8).
    private void grow() {
        var maximum = maximumLength();
        if (capacity >= maximum) {
            throw Traps.collectionTooLarge();
        }
        var doubled = capacity < FIRST_CAPACITY ? FIRST_CAPACITY : (long) capacity * GROWTH_FACTOR;
        var grownCapacity = (int) Math.min(doubled, maximum);
        var grown = Columns.allocate(shape(), grownCapacity);
        columns.copyInto(grown, length);
        columns = grown;
        capacity = grownCapacity;
    }

    /// Makes every element a copy of element 0, which generated code wrote, and counts each counted object that
    /// element holds once per element (R1): the storage of `filled(n, v)`, created with length `n`, whose `v`
    /// generated code owns, writes at entry 0 without moving it, and releases after this call (design 1.2,
    /// 2.3). Does nothing to a storage without elements. Allocates nothing, unless a function value would
    /// saturate, in which case the elements its holders cannot count hold heap copies of it (F3).
    public void fill() {
        if (length == 0) {
            return;
        }
        var meter = shape().meter();
        if (meter != null) {
            growForCopies(meter);
        }
        columns.fillFromFirst(length);
        var shape = shape();
        for (var index = 0; index < shape.countedColumnCount(); index++) {
            var column = columns.reference(shape.countedColumn(index));
            if (column[0] instanceof Storage held) {
                held.addHolders(length);
            } else if (column[0] instanceof FunctionValue) {
                FunctionValue.addFilledHolders(column, length);
            }
        }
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
    /// change unless `0 <= index < length`. The counted objects the element held are not released: they move to
    /// the owned value the removal returns, which generated code read before the call (plan refinement 13).
    public void removeAt(int index) {
        requireUnpinned();
        checkIndex(index);
        columns.closeGap(index, length);
        length--;
    }

    /// Removes element `index`, moving the last element into its place; traps with `index out of bounds` before
    /// any change unless `0 <= index < length`. As for [#removeAt(int)], the element's counted objects move to
    /// its result.
    public void swapRemove(int index) {
        requireUnpinned();
        checkIndex(index);
        var last = length - 1;
        if (index == last) {
            columns.neutralise(last);
        } else {
            columns.moveAndNeutralise(last, index);
        }
        length--;
    }

    /// Removes the last element; traps with `index out of bounds` if there is none. As for [#removeAt(int)],
    /// the element's counted objects move to its result.
    public void removeLast() {
        requireUnpinned();
        if (length == 0) {
            throw Traps.indexOutOfBounds();
        }
        var last = length - 1;
        columns.neutralise(last);
        length = last;
    }

    /// The metered twin of [#appendSlot()] (milestone 8 design MT6, VS2): adds the new element's row and strings
    /// to the VM's size, trapping with `vm size exceeded` before it is published if they do not fit.
    public void appendSlotMetered() {
        growForSlot();
        length++;
    }

    /// The metered twin of [#insertSlot(int)], which charges the shift of the later elements (milestone 8 design
    /// 4.3) and adds the new element's bytes as [#appendSlotMetered()] does.
    public void insertSlotMetered(int index) {
        requireUnpinned();
        chargeShift(length - index);
        growForSlot();
        insertSlot(index);
    }

    /// Charges the shift of `moved` elements by one place (milestone 8 design 4.3), before it, releasing what the
    /// element at entry `length` holds if it traps, as [#growForSlot()] does.
    private void chargeShift(int moved) {
        try {
            meter().chargeWork((long) moved * shape().columnCount());
        } catch (ScriptTrap trap) {
            releaseCountedEntries(columns, length, length + 1);
            columns.neutraliseRange(length, length + 1);
            throw trap;
        }
    }

    /// Checks the new length against the limits' longest collection, charges the addition's bytes (design AL2,
    /// AL7) and adds the bytes of the element generated code wrote at entry `length` to the VM's size. If one
    /// traps, releases what the element holds and makes the entry neutral before the trap leaves, since no reader
    /// and no release would reach an entry beyond the length: the trap changes nothing (design VS4).
    private void growForSlot() {
        try {
            var meter = meter();
            meter.checkCollectionLength(length + 1L);
            meter.allocate(rowsBytes(Meter.ROWS_PER_ADDITION));
            meter.grow(entryBytes(length));
        } catch (ScriptTrap trap) {
            releaseCountedEntries(columns, length, length + 1);
            columns.neutraliseRange(length, length + 1);
            throw trap;
        }
    }

    /// Adds the bytes of the copies of element 0 [#fill()] makes to the VM's size. If they do not fit, clears the
    /// counted references of element 0 before the trap leaves: the storage does not count them yet, and the frame
    /// that owns them releases them, as it releases the storage (design VS4).
    private void growForCopies(Meter meter) {
        try {
            meter.grow((length - 1) * (entryBytes(0) - shape().rowBytes()));
        } catch (ScriptTrap trap) {
            var shape = shape();
            for (var index = 0; index < shape.countedColumnCount(); index++) {
                columns.reference(shape.countedColumn(index))[0] = null;
            }
            throw trap;
        }
    }

    /// The metered twin of [#removeAt(int)]: charges the shift of the later elements (milestone 8 design 4.3) and
    /// the removal's bytes (AL2), takes the element's row and strings from the VM's size, and shrinks the columns
    /// if they became sparse (AL1).
    public void removeAtMetered(int index) {
        requireUnpinned();
        var bytes = entryBytes(checkIndex(index));
        meter().chargeWork((long) (length - 1 - index) * shape().columnCount());
        meter().allocate(rowsBytes(Meter.ROWS_PER_REMOVAL));
        removeAt(index);
        meter().shrink(bytes);
        shrinkIfSparse();
    }

    /// The metered twin of [#swapRemove(int)]: charges the removal's bytes, takes the element's row and strings
    /// from the VM's size, and shrinks the columns if they became sparse.
    public void swapRemoveMetered(int index) {
        requireUnpinned();
        var bytes = entryBytes(checkIndex(index));
        meter().allocate(rowsBytes(Meter.ROWS_PER_REMOVAL));
        swapRemove(index);
        meter().shrink(bytes);
        shrinkIfSparse();
    }

    /// The metered twin of [#removeLast()]: charges the removal's bytes, takes the element's row and strings from
    /// the VM's size, and shrinks the columns if they became sparse.
    public void removeLastMetered() {
        requireUnpinned();
        if (length == 0) {
            throw Traps.indexOutOfBounds();
        }
        var bytes = entryBytes(length - 1);
        meter().allocate(rowsBytes(Meter.ROWS_PER_REMOVAL));
        removeLast();
        meter().shrink(bytes);
        shrinkIfSparse();
    }

    /// Replaces the columns of a metered VM's storage by ones of half the capacity when a removal left at most a
    /// quarter of it used, above the first capacity (milestone 8 design AL1); the removals that led here prepaid
    /// the allocation (AL3).
    private void shrinkIfSparse() {
        if (capacity > FIRST_CAPACITY && length <= capacity / SPARSE_FRACTION) {
            replaceColumns(capacity / GROWTH_FACTOR);
        }
    }

    /// Replaces the columns by new ones of `newCapacity` entries, at least the length, holding the elements, and
    /// drops the scratch of `removeWhere` and `sortBy`, which was made for the old columns (design AL1).
    private void replaceColumns(int newCapacity) {
        var replaced = Columns.allocate(shape(), newCapacity);
        columns.copyInto(replaced, length);
        columns = replaced;
        capacity = newCapacity;
        dropScratch();
    }

    /// Drops the scratch of `removeWhere` and `sortBy`.
    private void dropScratch() {
        marks = null;
        intKeys = null;
        floatKeys = null;
        longKeys = null;
        stringKeys = null;
        writtenKeys = null;
    }

    /// Stores `value` at entry `index` of `column`, a reference column of `storage`, in a metered VM (design VS2):
    /// the metered twin of the array store. A published element's store replaces what the old and the new reference
    /// count in the VM's size ([Meter#referenceBytes(Object)]: a string, a frozen copy), trapping with `vm size
    /// exceeded` before the store if they do not fit; an element being written beyond the length is counted when it
    /// is published.
    public static void storeReference(
            @Nullable Object[] column, int index, @Nullable Object value, ColumnStorage storage) {
        storage.meter().change(referenceChange(column, index, value, storage));
        column[index] = value;
    }

    /// Returns the change of the VM's size that storing `value` at entry `index` of `column`, a reference column of
    /// `storage`, makes in a metered VM (design VS2): what the new reference counts less what the old one counts
    /// for a published element, 0 for an element being written beyond the length, which is counted when it is
    /// published. Generated code sums the changes of a store of several scalars and checks them once, before its
    /// first write (design 9).
    public static long referenceChange(
            @Nullable Object[] column, int index, @Nullable Object value, ColumnStorage storage) {
        return index < storage.length ? Meter.referenceBytes(value) - Meter.referenceBytes(column[index]) : 0;
    }

    /// Removes every element, releasing the counted objects they held (R6), without shrinking the capacity
    /// (design 4.3). The length becomes 0 first, so that an `Error` in a release leaves the remaining entries
    /// beyond the length, where no count includes them: counts too high, never too low (R8).
    public void clear() {
        requireUnpinned();
        var oldLength = length;
        var meter = shape().meter();
        if (meter != null) {
            meter.allocate(rowsBytes(Meter.ROWS_PER_CLEAR));
            meter.shrink(sizeBytes() - shape().headerBytes());
        }
        length = 0;
        releaseCountedEntries(columns, oldLength);
        columns.neutraliseReferences(0, oldLength);
        if (meter != null && (long) capacity * shape().rowBytes() > Meter.KEPT_COLUMN_BYTES) {
            // A metered VM keeps no capacity its state cannot count, small columns excepted (design AL1).
            columns = shape().emptyColumns();
            capacity = 0;
            dropScratch();
        }
    }

    /// Traps with `collection is borrowed` if the storage is lent, or with `collection modified during iteration`
    /// if it is pinned (design 3.1 rules 3 and 5): the check `removeWhere` and `sortBy` make once their place is
    /// resolved, before they run any script code (milestone 6 design 4.2, step 2).
    public void checkUnpinned() {
        requireUnpinned();
    }

    /// The metered twin of [#checkUnpinned()]: charges the scratch of the `removeWhere` or `sortBy` that begins,
    /// `240 + 48 × length` bytes, before its first pass allocates any (milestone 8 design AL2).
    public void checkUnpinnedMetered() {
        requireUnpinned();
        meter().allocate(scratchBytes());
    }

    /// Returns the bytes a sort or a `removeWhere` of this storage charges for its scratch (design AL2).
    private long scratchBytes() {
        return Meter.SCRATCH_BYTES + (long) Meter.SCRATCH_BYTES_PER_ELEMENT * length;
    }

    /// Returns the length of the scratch arrays of `removeWhere` and `sortBy`: the capacity, or `cap(length)` in a
    /// metered VM, whose scratch follows the length (design AL1).
    private int scratchLength() {
        return shape().meter() == null ? capacity : cap(length);
    }

    /// Writes the mark of element `index`, `removed` or not, for [#removeMarked()] (milestone 6 design 4.2, step
    /// 4): `removeWhere`'s first pass writes every index's mark, set or cleared, so that no mark of an earlier,
    /// abandoned pass survives. The marks are made at the first call, for the capacity, and again when the
    /// capacity grew past them: an allocation point, before the mark changes.
    public void markForRemoval(int index, boolean removed) {
        var marked = marks;
        if (marked == null || marked.length < length) {
            RuntimeHooks.reach(RuntimeHooks.ALLOCATION);
            marked = new boolean[scratchLength()];
            marks = marked;
        }
        marked[index] = removed;
    }

    /// Removes the elements whose mark is set, keeping the order of the others, and returns how many it removed
    /// (milestone 6 design 4.2, step 6): runs no script code. From the first marked element, each column moves
    /// its kept elements down over the removed ones ([Columns#compactUnmarked(boolean[], int, int)]), a reference
    /// column moving the removed ones up; then the length becomes the number kept, and only then are the counted
    /// objects of the removed elements released (R6) and their entries made neutral, so that an `Error` in a
    /// release leaves counts too high, never too low (R8). Traps, before any change, if the storage is pinned or
    /// lent.
    public int removeMarked() {
        requireUnpinned();
        var marked = marks;
        var oldLength = length;
        if (marked == null) {
            return 0;
        }
        var first = 0;
        while (first < oldLength && !marked[first]) {
            first++;
        }
        if (first == oldLength) {
            return 0;
        }
        var kept = columns.compactUnmarked(marked, first, oldLength);
        var meter = shape().meter();
        if (meter != null) {
            meter.shrink(entriesBytes(kept, oldLength));
        }
        length = kept;
        releaseCountedEntries(columns, kept, oldLength);
        columns.neutraliseRange(kept, oldLength);
        return oldLength - kept;
    }

    /// The metered twin of [#removeMarked()] that generated code calls (milestone 8 design 4.3): charges the
    /// finishing pass, `length × columns / 16` steps, and the bytes of the removals (AL2) before it starts, once
    /// the storage is known to be unpinned, then shrinks the columns if they became sparse (AL1).
    public int removeMarkedMetered() {
        requireUnpinned();
        var marked = marks;
        if (marked != null && length > 0) {
            meter().chargeWork((long) length * shape().columnCount());
            meter().allocate(rowsBytes((long) Meter.ROWS_PER_REMOVAL * markedCount(marked)));
        }
        var removed = removeMarked();
        shrinkIfSparse();
        return removed;
    }

    /// Returns how many of the elements `marked` marks.
    private int markedCount(boolean[] marked) {
        var count = 0;
        for (var index = 0; index < length; index++) {
            if (marked[index]) {
                count++;
            }
        }
        return count;
    }

    /// Writes the `i32` key of element `index` for [#sortByKeys(boolean)] (milestone 6 design 4.2): `sortBy`'s
    /// first pass writes every index's key. The keys are made as the marks are.
    public void setIntKey(int index, int key) {
        var keys = intKeys;
        if (keys == null || keys.length < length) {
            RuntimeHooks.reach(RuntimeHooks.ALLOCATION);
            keys = new int[scratchLength()];
            intKeys = keys;
        }
        keys[index] = key;
        writtenKeys = keys;
    }

    /// Writes the `f32` key of element `index`, as [#setIntKey(int, int)] does.
    public void setFloatKey(int index, float key) {
        var keys = floatKeys;
        if (keys == null || keys.length < length) {
            RuntimeHooks.reach(RuntimeHooks.ALLOCATION);
            keys = new float[scratchLength()];
            floatKeys = keys;
        }
        keys[index] = key;
        writtenKeys = keys;
    }

    /// Writes the `i64` key of element `index`, as [#setIntKey(int, int)] does.
    public void setLongKey(int index, long key) {
        var keys = longKeys;
        if (keys == null || keys.length < length) {
            RuntimeHooks.reach(RuntimeHooks.ALLOCATION);
            keys = new long[scratchLength()];
            longKeys = keys;
        }
        keys[index] = key;
        writtenKeys = keys;
    }

    /// Writes the `string` key of element `index`, as [#setIntKey(int, int)] does.
    public void setReferenceKey(int index, Object key) {
        var keys = stringKeys;
        if (keys == null || keys.length < length) {
            RuntimeHooks.reach(RuntimeHooks.ALLOCATION);
            keys = new Object[scratchLength()];
            stringKeys = keys;
        }
        keys[index] = key;
        writtenKeys = keys;
    }

    /// Sorts the elements stably by the keys `sortBy`'s first pass wrote, ascending or, when `descending`,
    /// descending (milestone 6 design 4.2): runs no script code. The order is computed first, in the shape's
    /// scratch arrays, which grow first when shorter (an allocation point); then every column is permuted in
    /// place; then the `string` keys are cleared, so that the scratch keeps no string alive. Traps, before any
    /// change, if the storage is pinned or lent.
    public void sortByKeys(boolean descending) {
        requireUnpinned();
        var keys = writtenKeys;
        if (length > 1 && keys != null) {
            permuteBy(keys, descending);
        }
        if (keys instanceof Object[] strings) {
            Arrays.fill(strings, 0, length, null);
        }
    }

    /// Sorts the elements, of type `i32`, `i64`, `f32` or `string`, by their value, ascending or, when `descending`,
    /// descending (milestone 6 design 4.2): `sort()` and `sortDescending()`. The same stable merge sort as
    /// [#sortByKeys(boolean)], whose keys are the element column itself, except that `i32` elements are sorted in
    /// place ([#sortIntsInPlace(int[], boolean)]). Traps, before any change, if the storage is pinned or lent.
    public void sortElements(boolean descending) {
        requireUnpinned();
        if (length > 1) {
            // A metered VM charges a sort's scratch before it is allocated (milestone 8 design AL2).
            var meter = shape().meter();
            if (meter != null) {
                meter.allocate(scratchBytes());
            }
            var column = elementColumn();
            if (column instanceof int[] ints) {
                sortIntsInPlace(ints, descending);
            } else {
                permuteBy(column, descending);
            }
        }
    }

    /// Sorts the first `length` entries of `ints`, the column of `i32` elements, with `Arrays.sort`, then reverses
    /// them when `descending` (milestone 9 design 9, P1). Equal `i32`s cannot be told apart, so an unstable sort
    /// gives the merge sort's result, without its order array and permutation. A metered VM charges the merge
    /// sort's steps; the buffer the JDK's sort may allocate for input made of a few long sorted runs is covered by
    /// the scratch [#sortElements(boolean)] charged.
    private void sortIntsInPlace(int[] ints, boolean descending) {
        var meter = shape().meter();
        if (meter != null) {
            chargeSort(meter, ints);
        }
        Arrays.sort(ints, 0, length);
        if (descending) {
            reverse(ints, length);
        }
    }

    /// Reverses the first `count` entries of `ints`.
    private static void reverse(int[] ints, int count) {
        for (var low = 0; low < count / 2; low++) {
            var high = count - 1 - low;
            var held = ints[low];
            ints[low] = ints[high];
            ints[high] = held;
        }
    }

    /// Returns the one column of an element of type `i32`, `i64`, `f32` or `string`.
    private Object elementColumn() {
        var shape = shape();
        if (shape.intColumns() > 0) {
            return columns.integer(0);
        }
        if (shape.floatColumns() > 0) {
            return columns.floating(0);
        }
        if (shape.longColumns() > 0) {
            return columns.longInteger(0);
        }
        return columns.reference(0);
    }

    /// Orders the elements by `keys` and permutes every column into that order. In a metered VM, charges the sort
    /// first ([#chargeSort(Meter, Object)]).
    private void permuteBy(Object keys, boolean descending) {
        var shape = shape();
        var meter = shape.meter();
        if (meter != null) {
            chargeSort(meter, keys);
        }
        var order = shape.sortOrder(length);
        KeySort.sort(keys, descending, order, shape.sortScratch(), length);
        columns.permute(order, length);
        if (meter != null) {
            shape.dropLongSortArrays();
        }
    }

    /// Charges a sort by `keys` to `meter` (milestone 8 design 4.3): its `n × ceil(log2 n)` comparisons, each
    /// weighing one step more per 16 units of the longest string key, and the permutation's scalars.
    private void chargeSort(Meter meter, Object keys) {
        var comparisons = (long) length * (Integer.SIZE - Integer.numberOfLeadingZeros(length - 1));
        meter.chargeIterations(comparisons, 1 + longestKey(keys) / Meter.UNITS_PER_STEP);
        meter.chargeWork((long) length * shape().columnCount());
    }

    /// Returns the length of the longest of the first `length` keys if they are strings, 0 otherwise.
    private int longestKey(Object keys) {
        var longest = 0;
        if (keys instanceof Object[] strings) {
            for (var index = 0; index < length; index++) {
                longest = Math.max(longest, ((String) strings[index]).length());
            }
        }
        return longest;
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
        if (storage.pins() > 0) {
            return storage.copy();
        }
        storage.addHolder();
        return storage;
    }

    /// Releases `storage`, a counted reference that is dropped (R4, R5, R6), and returns `null`, which
    /// generated code stores into the reference's slot. A storage whose `holders` reaches 0 releases its
    /// counted entries in turn. An immortal storage, and `null`, are left as they are.
    public static @Nullable ColumnStorage release(@Nullable ColumnStorage storage) {
        RuntimeHooks.reach(RuntimeHooks.RELEASE);
        if (storage != null) {
            storage.removeHolder();
        }
        return null;
    }

    /// Returns the number of entries of each column.
    public int capacity() {
        return capacity;
    }

    @Override
    public int entryCount() {
        return length;
    }

    @Override
    public boolean isLive(int entry) {
        return true;
    }

    /// Makes every entry beyond the length neutral: those of an element an `Error` left written but unpublished
    /// (R8). Called by the recount, after it counted the references of the first `length` entries only.
    @Override
    public void neutraliseBeyondLength() {
        columns.neutraliseRange(length, capacity);
    }
}
