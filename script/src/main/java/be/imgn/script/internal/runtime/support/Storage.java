package be.imgn.script.internal.runtime.support;

import org.jspecify.annotations.Nullable;

/// What the two storage classes share (milestone 5 design 4.2): the shape of their columns, the counters of value
/// semantics (design 2.3) and the walks over the collections their entries hold, so that a list of maps, a map of
/// lists and any chain mixing both are copied, released, recounted and checked alike.
///
/// - **holders** is the exact number of counted references to the storage (design 2.3); a change in place needs it to
///   be at most 1, otherwise the place detaches its own copy first (design 2.4).
/// - **pins** and **lends** count the running `for var` loops and loans that hold it (design 3.2). Every method that
///   changes the length traps before any change while either is above 0 (`collection is borrowed` first, then
///   `collection modified during iteration`), and so does the replacement check before a store replaces it.
/// - **immortal** storages (R7: an installation's empty storages, and one saturated by retains) keep `holders` at
///   [Integer#MAX_VALUE], so that every change detaches them, and retains and releases leave them as they are.
/// - **version** is read and advanced only by the test-only borrow checker ([BorrowChecks]).
/// - **next** links the storages a release reaching 0 holders still has to walk (R6), so that releasing nested data
///   neither recurses nor allocates, whichever classes the chain mixes.
///
/// Generated code never names this class: every member it calls is declared by [ColumnStorage] or [MapStorage]
/// with their own types. The public methods here are for the runtime (the recount, the host entries and the
/// loader).
public abstract sealed class Storage permits ColumnStorage, MapStorage {

    /// The holders of an immortal storage (R7).
    static final int IMMORTAL_HOLDERS = Integer.MAX_VALUE;

    private final ColumnShape shape;
    private int holders;
    private int pins;
    private int lends;
    private boolean immortal;
    private int version;
    private @Nullable Storage next;

    Storage(ColumnShape shape, int holders) {
        this.shape = shape;
        this.holders = holders;
    }

    /// Returns the shape of the storage's columns.
    public final ColumnShape shape() {
        return shape;
    }

    /// Returns the number of entries the walks look at: the length of an array or a list, the entries of a map
    /// including the removed ones, which [#isLive(int)] tells apart.
    public abstract int entryCount();

    /// Returns whether entry `entry`, below [#entryCount()], holds an element or a map entry: always for an array
    /// or a list, unless removed for a map.
    public abstract boolean isLive(int entry);

    /// Returns the reference column `column`.
    public abstract @Nullable Object[] referenceColumn(int column);

    /// Makes every entry beyond the published ones neutral: those of an element or a map entry an `Error` left
    /// written but unpublished (R8). Called by the recount, after it counted the references of the published
    /// entries only.
    public abstract void neutraliseBeyondLength();

    /// Returns a copy of this storage, held once, with the same capacity, each collection entry retained for it.
    abstract Storage copy();

    public final int holders() {
        return holders;
    }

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
        holders = foundHolders;
        pins = permanentPins;
        lends = 0;
    }

    /// Makes the storage immortal (R7): an installation's empty storage.
    final void makeImmortal() {
        holders = IMMORTAL_HOLDERS;
        immortal = true;
    }

    /// Returns whether a change must detach the storage first: whether another counted reference holds it, or a
    /// loan does, in which case the detach traps (design 2.4, 3.1 rule 5).
    final boolean shared() {
        return holders > 1 || lends > 0;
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
        holders++;
        if (holders == IMMORTAL_HOLDERS) {
            immortal = true;
        }
    }

    /// Adds `count` holders, unless the storage is immortal; holders that would reach [Integer#MAX_VALUE] make it
    /// immortal (R7).
    final void addHolders(int count) {
        if (immortal) {
            return;
        }
        var total = (long) holders + count;
        if (total >= IMMORTAL_HOLDERS) {
            holders = IMMORTAL_HOLDERS;
            immortal = true;
        } else {
            holders = (int) total;
        }
    }

    /// Removes one holder, unless the storage is immortal; a storage left without holders releases its collection
    /// entries in turn (R6).
    final void removeHolder() {
        if (immortal) {
            return;
        }
        holders--;
        if (holders == 0) {
            releaseContents(this);
        }
    }

    /// Returns `entry`, a value of a collection column, retained for a copy of its holder (R1, R6): the same
    /// storage with one holder more, or a copy of a pinned one; `null` for `null`.
    static @Nullable Object retainEntry(@Nullable Object entry) {
        if (entry instanceof ColumnStorage storage) {
            return ColumnStorage.retain(storage);
        }
        if (entry instanceof MapStorage storage) {
            return MapStorage.retain(storage);
        }
        return entry;
    }

    /// Releases `entry`, a value of a collection column that its holder drops (R6); does nothing for `null`.
    static void releaseEntry(@Nullable Object entry) {
        RuntimeHooks.reach(RuntimeHooks.RELEASE);
        if (entry instanceof Storage storage) {
            storage.removeHolder();
        }
    }

    /// Retains, in `columns`, a copy of this storage's columns, each collection entry of the first `count`
    /// entries that are live, and stores what the retain returns.
    final void retainCollectionEntries(Columns columns, int count) {
        for (var index = 0; index < shape.collectionColumnCount(); index++) {
            var column = columns.reference(shape.collectionColumn(index));
            for (var entry = 0; entry < count; entry++) {
                if (isLive(entry)) {
                    column[entry] = retainEntry(column[entry]);
                }
            }
        }
    }

    /// Releases the collections held by the first `count` entries of `columns`, a storage's columns that no
    /// reader sees any more, setting each to `null` before its release, so that an `Error` in a release leaves
    /// the remaining ones counted too high, never too low (R8).
    final void releaseCollectionEntries(Columns columns, int count) {
        for (var index = 0; index < shape.collectionColumnCount(); index++) {
            var column = columns.reference(shape.collectionColumn(index));
            for (var entry = 0; entry < count; entry++) {
                var held = column[entry];
                column[entry] = null;
                releaseEntry(held);
            }
        }
    }

    /// Releases the collection entries of `first`, which has no holder left, and of every storage that loses its
    /// last holder that way, through a work list chained by `next`: neither recursion nor allocation, so a chain
    /// of any depth is released (R6). Kept apart from the releases generated code calls, so that they stay small
    /// enough for the JIT to inline.
    private static void releaseContents(Storage first) {
        @Nullable Storage pending = first;
        while (pending != null) {
            var storage = pending;
            pending = storage.next;
            storage.next = null;
            pending = storage.releaseEntries(pending);
        }
    }

    /// Removes one holder from each collection the live entries of this storage hold, this storage having no
    /// holder left; returns `pending` with each storage that lost its last holder chained in front of it.
    private @Nullable Storage releaseEntries(@Nullable Storage pending) {
        var chain = pending;
        for (var index = 0; index < shape.collectionColumnCount(); index++) {
            var column = referenceColumn(shape.collectionColumn(index));
            for (var entry = 0; entry < entryCount(); entry++) {
                if (isLive(entry) && column[entry] instanceof Storage held && !held.immortal) {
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

    final int version() {
        return version;
    }

    final void advanceVersion() {
        version++;
    }
}
