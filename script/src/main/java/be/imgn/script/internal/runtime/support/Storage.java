package be.imgn.script.internal.runtime.support;

import org.jspecify.annotations.Nullable;

/// What the two storage classes share (milestone 5 design 4.2): the shape of their columns, the counters of
/// value semantics (design 2.3) and the walks over the counted objects their entries hold, so that a list of
/// maps, a map of lists, a list of function values and any chain mixing them are copied, released, recounted
/// and checked alike.
///
/// - **holders** ([Counted]) is the exact number of counted references to the storage (design 2.3); a change in
///   place needs it to be at most 1, otherwise the place detaches its own copy first (design 2.4).
/// - **pins** and **lends** count the running `for var` loops and loans that hold it (design 3.2). Every method that
///   changes the length traps before any change while either is above 0 (`collection is borrowed` first, then
///   `collection modified during iteration`), and so does the replacement check before a store replaces it.
/// - **immortal** storages (R7: an installation's empty storages, and one saturated by retains) keep `holders` at
///   [Integer#MAX_VALUE], so that every change detaches them, and retains and releases leave them as they are.
/// - **version** and **next** are [Counted]'s: the borrow checker's version and the link of R6's work list.
///
/// Generated code never names this class: every member it calls is declared by [ColumnStorage] or [MapStorage]
/// with their own types. The public methods here are for the runtime (the recount, the host entries and the
/// loader).
public abstract sealed class Storage extends Counted permits ColumnStorage, MapStorage {

    /// The capacity a storage grows to when it is smaller, the first step of the growth sequence.
    static final int FIRST_CAPACITY = 8;

    private final ColumnShape shape;
    private int pins;
    private int lends;
    private boolean immortal;

    /// Whether the storage is an installation's immortal empty storage, never one made immortal otherwise.
    private boolean emptyConstant;

    Storage(ColumnShape shape, int holders) {
        super(holders);
        this.shape = shape;
    }

    /// Returns the shape of the storage's columns.
    public final ColumnShape shape() {
        return shape;
    }

    /// Returns the number of entries the walks look at: the length of an array or a list, the entries of a map
    /// including the removed ones, which [#isLive(int)] tells apart.
    public abstract int entryCount();

    /// Returns the number of elements of an array or a list, or of entries of a map, removed ones excepted.
    public abstract int length();

    /// Returns whether entry `entry`, below [#entryCount()], holds an element or a map entry: always for an array
    /// or a list, unless removed for a map.
    public abstract boolean isLive(int entry);

    /// Returns the reference column `column`.
    public abstract @Nullable Object[] referenceColumn(int column);

    /// Makes every entry beyond the published ones neutral: those of an element or a map entry an `Error` left
    /// written but unpublished (R8). Called by the recount, after it counted the references of the published
    /// entries only.
    public abstract void neutraliseBeyondLength();

    /// Returns the bytes this storage holds in the model of the VM's size (milestone 8 design VS1): its header,
    /// a row per element or live map entry, and what each reference its live entries hold counts
    /// ([Meter#referenceBytes(Object)]: a string, a frozen copy). For the runtime.
    @Override
    public final long sizeBytes() {
        // A row per live entry at once, so that a storage without reference columns is sized in constant time.
        var bytes = shape.headerBytes() + (long) shape.rowBytes() * length();
        for (var column = 0; column < shape.referenceColumns(); column++) {
            var references = referenceColumn(column);
            for (var entry = 0; entry < entryCount(); entry++) {
                if (isLive(entry)) {
                    bytes += Meter.referenceBytes(references[entry]);
                }
            }
        }
        return bytes;
    }

    @Override
    public final long ownBytes() {
        var bytes = shape.headerBytes() + (long) shape.rowBytes() * length();
        for (var column = 0; column < shape.referenceColumns(); column++) {
            var references = referenceColumn(column);
            for (var entry = 0; entry < entryCount(); entry++) {
                if (isLive(entry)) {
                    bytes += Meter.stringBytes(references[entry]);
                }
            }
        }
        return bytes;
    }

    /// Returns the bytes entry `entry` holds in the model of the VM's size: its row and what each of its references
    /// counts. An entry being published or removed counts this much.
    final long entryBytes(int entry) {
        var bytes = (long) shape.rowBytes();
        for (var column = 0; column < shape.referenceColumns(); column++) {
            bytes += Meter.referenceBytes(referenceColumn(column)[entry]);
        }
        return bytes;
    }

    /// Returns the bytes of the live entries from `from` to `to - 1`, as [#entryBytes(int)] counts each.
    final long entriesBytes(int from, int to) {
        var bytes = 0L;
        for (var entry = from; entry < to; entry++) {
            if (isLive(entry)) {
                bytes += entryBytes(entry);
            }
        }
        return bytes;
    }

    /// Returns `cap(count)` (milestone 8 design AL1): the smallest step of the growth sequence, 8, 16, 32 and so on
    /// up to the largest length, that is at least `count`.
    static int cap(int count) {
        if (count <= FIRST_CAPACITY) {
            return FIRST_CAPACITY;
        }
        var step = Integer.highestOneBit(count - 1);
        return step > Integer.MAX_VALUE / 2 ? ColumnStorage.MAXIMUM_LENGTH : step << 1;
    }

    /// Returns the bytes a creation or a copy of `length` elements or entries charges against the allocation
    /// budget for a storage of `shape` (design AL2): the header, the storage's objects
    /// ([Meter#STORAGE_OBJECT_BYTES]), and [Meter#ROWS_PER_CREATED_ROW] rows per row of `cap(length)`.
    static long creationBytes(ColumnShape shape, int length) {
        return shape.headerBytes()
                + Meter.STORAGE_OBJECT_BYTES
                + (long) Meter.ROWS_PER_CREATED_ROW * cap(length) * shape.rowBytes();
    }

    /// Returns the bytes `rows` rows charge against the allocation budget.
    final long rowsBytes(long rows) {
        return rows * shape.rowBytes();
    }

    /// Returns the meter of the storage's VM, which a metered twin, called only by the code of a metered engine,
    /// reaches through the shape (milestone 8 design AL6).
    final Meter meter() {
        var meter = shape.meter();
        if (meter == null) {
            throw new IllegalStateException("a metered operation on a storage of an unmetered VM");
        }
        return meter;
    }

    /// Returns a copy of this storage, held once, with the same capacity, each counted entry retained for it.
    abstract Storage copy();

    /// Returns a copy of this storage, held once, with the same capacity and the same entries, none retained:
    /// what [#copy()] retains, and what freezing makes immortal.
    abstract Storage unretainedCopy();

    public final int pins() {
        return pins;
    }

    public final int lends() {
        return lends;
    }

    public final boolean isImmortal() {
        return immortal;
    }

    /// Sets the counters as the recount found them (design 2.3): `holders` references, no pin and no loan. The
    /// recount never calls it on an immortal storage.
    public final void resetCounts(int foundHolders) {
        resetCounts(foundHolders, 0);
    }

    /// Sets the counters as the recount found them: `holders` references, the permanent pins of the host arrays
    /// whose storage this is (design 2.3), and no loan. The recount never calls it on an immortal storage.
    public final void resetCounts(int foundHolders, int permanentPins) {
        setHolders(foundHolders);
        pins = permanentPins;
        lends = 0;
    }

    /// Makes the storage immortal (R7): an installation's empty storage.
    final void makeImmortal() {
        setHolders(IMMORTAL_HOLDERS);
        immortal = true;
    }

    /// Makes a storage a load builds immortal, as its save says (milestone 7 design 4.5): saved storages keep
    /// their immortal flag, which decides copies. Such a storage is a frozen copy, the only immortal storage a save
    /// holds, which a VM's size counts by its deep size (milestone 8 design VS3). For the runtime.
    public final void makeLoadedImmortal() {
        makeImmortal();
        markFrozen();
    }

    /// Returns whether the storage is an installation's immortal empty storage (R7), the storage of an empty
    /// literal: not a value of the VM's state, but a constant of the installation, which a save writes as a
    /// reference to the empty constant of its shape (milestone 7 design 4.2). A storage made immortal by
    /// retains or by freezing is none. For the runtime.
    public final boolean isEmptyConstant() {
        return emptyConstant;
    }

    /// Makes the storage an installation's immortal empty storage ([#isEmptyConstant()]).
    final void makeEmptyConstant() {
        makeImmortal();
        emptyConstant = true;
    }

    /// Returns whether a change must detach the storage first: whether another counted reference holds it, or a
    /// loan does, in which case the detach traps (design 2.4, 3.1 rule 5).
    final boolean shared() {
        return holders() > 1 || lends > 0;
    }

    /// Traps with `collection is borrowed` if the storage is lent (3.1 rule 5), before a detach changes anything.
    final void requireNotLent() {
        if (lends > 0) {
            throw Traps.collectionBorrowed();
        }
    }

    /// Traps with `collection is borrowed` if the storage is lent, or with `collection modified during iteration`
    /// if it is pinned (design 3.1 rules 3 and 5), before a change of its length or its replacement.
    final void requireUnpinned() {
        requireNotLent();
        if (pins > 0) {
            throw Traps.collectionModifiedDuringIteration();
        }
    }

    /// Adds one holder, unless the storage is immortal; the holder that reaches [Integer#MAX_VALUE] makes it
    /// immortal (R7).
    final void addHolder() {
        if (immortal) {
            return;
        }
        var added = holders() + 1;
        setHolders(added);
        if (added == IMMORTAL_HOLDERS) {
            immortal = true;
        }
    }

    /// Adds `count` holders, unless the storage is immortal; holders that would reach [Integer#MAX_VALUE] make it
    /// immortal (R7).
    final void addHolders(int count) {
        if (immortal) {
            return;
        }
        var total = (long) holders() + count;
        if (total >= IMMORTAL_HOLDERS) {
            setHolders(IMMORTAL_HOLDERS);
            immortal = true;
        } else {
            setHolders((int) total);
        }
    }

    /// Removes one holder, unless the storage is immortal; a storage left without holders releases its counted
    /// entries in turn (R6).
    final void removeHolder() {
        if (immortal) {
            return;
        }
        var left = holders() - 1;
        setHolders(left);
        if (left == 0) {
            releaseContents(this);
        }
    }

    @Override
    final boolean dropHolder() {
        if (immortal) {
            return false;
        }
        var left = holders() - 1;
        setHolders(left);
        return left == 0;
    }

    /// Returns `entry`, a value of a counted column, retained for a copy of its holder (R1, R6, F2): the same
    /// storage or function value with one holder more, a copy of a pinned storage, or a heap copy of a function
    /// value a retain would saturate; `null` for `null`.
    static @Nullable Object retainEntry(@Nullable Object entry) {
        if (entry instanceof ColumnStorage storage) {
            return ColumnStorage.retain(storage);
        }
        if (entry instanceof MapStorage storage) {
            return MapStorage.retain(storage);
        }
        if (entry instanceof FunctionValue value) {
            return FunctionValue.retain(value);
        }
        return entry;
    }

    /// Releases `entry`, a value of a counted column that its holder drops (R6); does nothing for `null`.
    static void releaseEntry(@Nullable Object entry) {
        RuntimeHooks.reach(RuntimeHooks.RELEASE);
        if (entry instanceof Storage storage) {
            storage.removeHolder();
        } else if (entry instanceof FunctionValue value) {
            value.removeHolder();
        }
    }

    /// Retains, in `columns`, a copy of this storage's columns, each counted entry of the first `count` entries
    /// that are live, and stores what the retain returns.
    final void retainCountedEntries(Columns columns, int count) {
        for (var index = 0; index < shape.countedColumnCount(); index++) {
            var column = columns.reference(shape.countedColumn(index));
            for (var entry = 0; entry < count; entry++) {
                if (isLive(entry)) {
                    column[entry] = retainEntry(column[entry]);
                }
            }
        }
    }

    /// Releases the counted objects held by the first `count` entries of `columns`, a storage's columns that no
    /// reader sees any more, setting each to `null` before its release, so that an `Error` in a release leaves
    /// the remaining ones counted too high, never too low (R8).
    final void releaseCountedEntries(Columns columns, int count) {
        releaseCountedEntries(columns, 0, count);
    }

    /// Releases the counted objects held by entries `from` to `to - 1` of `columns`, which no reader sees any
    /// more, as [#releaseCountedEntries(Columns, int)] does.
    final void releaseCountedEntries(Columns columns, int from, int to) {
        for (var index = 0; index < shape.countedColumnCount(); index++) {
            var column = columns.reference(shape.countedColumn(index));
            for (var entry = from; entry < to; entry++) {
                var held = column[entry];
                column[entry] = null;
                releaseEntry(held);
            }
        }
    }

    /// Removes one holder from each counted object the live entries of this storage hold, this storage having
    /// no holder left, and, in a metered VM,
    /// takes its bytes from the VM's size.
    @Override
    final @Nullable Counted releaseHeld(@Nullable Counted pending) {
        var meter = shape.meter();
        if (meter != null) {
            meter.shrink(sizeBytes());
        }
        var chain = pending;
        for (var index = 0; index < shape.countedColumnCount(); index++) {
            var column = referenceColumn(shape.countedColumn(index));
            for (var entry = 0; entry < entryCount(); entry++) {
                if (isLive(entry)) {
                    chain = dropHeld(column[entry], chain);
                }
            }
        }
        return chain;
    }

    @Override
    final boolean freezesAsItIs() {
        return immortal && shape.countedColumnCount() == 0;
    }

    @Override
    final Storage frozenShell() {
        RuntimeHooks.reach(RuntimeHooks.FREEZE);
        // The copy of a freezing for Java (milestone 8 design 4.3, AL2), charged like any copy.
        var meter = shape.meter();
        if (meter != null) {
            meter.chargeWork((long) length() * shape.columnCount());
            meter.allocate(creationBytes(shape, length()));
        }
        var copy = unretainedCopy();
        copy.makeImmortal();
        copy.markFrozen();
        return copy;
    }

    @Override
    final void freezeHeld(Freezing freezing) {
        for (var index = 0; index < shape.countedColumnCount(); index++) {
            var column = referenceColumn(shape.countedColumn(index));
            for (var entry = 0; entry < entryCount(); entry++) {
                if (isLive(entry)) {
                    column[entry] = freezing.frozen(column[entry]);
                }
            }
        }
    }

    /// Adds a pin: a `for var` loop whose path passes through the storage began (design 3.2).
    final void addPin() {
        pins++;
    }

    final void removePin() {
        pins--;
    }

    /// Adds a loan: an operation protected the storage while it is pinned (design 3.2).
    final void addLend() {
        lends++;
    }

    final void removeLend() {
        lends--;
    }
}
