package be.imgn.script.internal.runtime.support;

import org.jspecify.annotations.Nullable;

/// The pin stack of a VM (milestone 5 design 3.2): every pin, loan and counting protection of the running calls, so
/// that each loop or operation undoes its own at its end, and a host entry undoes those of the calls a trap unwound.
///
/// Generated code reads the [#depth()] into a hidden local before a loop or an operation that will push entries,
/// pushes them, and unwinds to that depth at every end of the loop or operation ([#unwindTo(int)]). An entry is a
/// storage and the counter its push incremented:
///
/// - a **pin** ([#pin(ColumnStorage)], [#pin(MapStorage)]) incremented `pins`: a `for var` loop whose path passes
/// through the storage;
/// - a **loan** incremented `lends`: a protection of a pinned storage, which then traps every change (3.1 rule 5);
/// - a **counting protection** incremented `holders`, so undoing it is a release (design 2.3, R3).
///
/// Each push grows the arrays first and increments the storage's counter last, with no call or allocation between,
/// and each pop removes the entry before it undoes it (R8): an `Error` can never leave an increment without its entry,
/// nor make an outer unwinding undo an entry twice. The VM loads its pin stack as a linkage entry; between calls from
/// the host it is empty. Each method that takes a storage has an overload per storage class, which generated code
/// calls with the class it holds.
public final class PinStack {

    /// The kind of an entry that incremented `holders`.
    public static final byte COUNTING = 0;

    /// The kind of an entry that incremented `lends`.
    public static final byte LENDING = 1;

    /// The kind of an entry that incremented `pins`.
    public static final byte PINNING = 2;

    /// The number of entries the arrays hold at first; they double each time a push finds them full.
    private static final int FIRST_CAPACITY = 16;

    /// How many times larger full arrays grow.
    private static final int GROWTH_FACTOR = 2;

    private @Nullable Storage[] storages = new Storage[FIRST_CAPACITY];
    private byte[] kinds = new byte[FIRST_CAPACITY];
    private int depth;

    /// Returns the number of entries.
    public int depth() {
        return depth;
    }

    /// Pins `storage`, a collection on the path of a `for var` loop that resolved its place (design 3.1 rule 2):
    /// pushes it, then adds a pin. Traps with `collection is borrowed`, before anything changes, if it is lent.
    public void pin(ColumnStorage storage) {
        pinStorage(storage);
    }

    /// Pins `storage`, a map on the path of a `for var` loop, as [#pin(ColumnStorage)] pins an array or a list.
    public void pin(MapStorage storage) {
        pinStorage(storage);
    }

    private void pinStorage(Storage storage) {
        RuntimeHooks.reach(RuntimeHooks.PIN);
        if (storage.lends() > 0) {
            throw Traps.collectionBorrowed();
        }
        push(storage, PINNING);
        storage.addPin();
    }

    /// Protects `storage`, an operand that code between its read and its last use could release or change
    /// (R3): pushes it, then lends it if it is pinned (3.1 rule 5), or adds a holder otherwise. Does nothing for
    /// `null`, an unused sum-type slot.
    public void protect(@Nullable ColumnStorage storage) {
        protectStorage(storage);
    }

    /// Protects `storage`, a map, as [#protect(ColumnStorage)] protects an array or a list.
    public void protect(@Nullable MapStorage storage) {
        protectStorage(storage);
    }

    private void protectStorage(@Nullable Storage storage) {
        RuntimeHooks.reach(RuntimeHooks.PROTECT);
        if (storage == null) {
            return;
        }
        if (storage.pins() > 0) {
            push(storage, LENDING);
            storage.addLend();
        } else {
            push(storage, COUNTING);
            storage.addHolder();
        }
    }

    /// Pushes the entry `storage` of `kind`, growing the arrays first if they are full.
    private void push(Storage storage, byte kind) {
        if (depth == storages.length) {
            grow();
        }
        storages[depth] = storage;
        kinds[depth] = kind;
        depth++;
    }

    private void grow() {
        RuntimeHooks.reach(RuntimeHooks.ALLOCATION);
        var grownCapacity = storages.length * GROWTH_FACTOR;
        var grownStorages = new Storage[grownCapacity];
        var grownKinds = new byte[grownCapacity];
        System.arraycopy(storages, 0, grownStorages, 0, depth);
        System.arraycopy(kinds, 0, grownKinds, 0, depth);
        storages = grownStorages;
        kinds = grownKinds;
    }

    /// Pops and undoes the entries above `targetDepth`, the most recent first, each popped before it is undone: a pin
    /// or a loan is removed, a counting protection released. Does nothing if the stack is at or below that depth
    /// already, so that every exit of a loop or an operation may unwind.
    public void unwindTo(int targetDepth) {
        RuntimeHooks.reach(RuntimeHooks.UNWIND);
        while (depth > targetDepth) {
            depth--;
            var storage = storages[depth];
            storages[depth] = null;
            switch (kinds[depth]) {
                case PINNING -> storage.removePin();
                case LENDING -> storage.removeLend();
                default -> releaseProtected(storage);
            }
        }
    }

    /// Releases `storage`, whose counting protection an unwinding undoes, through its class's release.
    private static void releaseProtected(Storage storage) {
        if (storage instanceof MapStorage map) {
            MapStorage.release(map);
        } else {
            ColumnStorage.release((ColumnStorage) storage);
        }
    }

    /// Returns the storage of entry `index`, counted from the bottom; for the runtime's checks.
    public @Nullable Storage storageAt(int index) {
        return storages[index];
    }

    /// Returns the kind of entry `index`, counted from the bottom: [#COUNTING], [#LENDING] or [#PINNING]; for the
    /// runtime's checks.
    public byte kindAt(int index) {
        return kinds[index];
    }
}
