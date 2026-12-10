package be.imgn.script.internal.runtime.support;

import org.jspecify.annotations.Nullable;

/// The pin stack of a VM (milestone 5 design 3.2): every protection of the running calls, so that each operation or
/// loop undoes its own at its end, and a host entry undoes those of the calls a trap unwound.
///
/// Generated code reads the [#depth()] into a hidden local before an operation or a loop that will push entries,
/// pushes them, and unwinds to that depth at every end of the operation or loop ([#unwindTo(int)]). An entry is a
/// storage and the counter its push incremented; a **counting protection** incremented `holders`, so undoing it is a
/// release (design 2.3, R3).
///
/// Each push grows the arrays first and increments the storage's counter last, with no call or allocation between,
/// and each pop removes the entry before it undoes it (R8): an `Error` can never leave an increment without its entry,
/// nor make an outer unwinding undo an entry twice. The VM loads its pin stack as a linkage entry; between calls from
/// the host it is empty.
public final class PinStack {

    /// The kind of an entry that incremented `holders`.
    public static final byte COUNTING = 0;

    /// The number of entries the arrays hold at first; they double each time a push finds them full.
    private static final int FIRST_CAPACITY = 16;

    /// How many times larger full arrays grow.
    private static final int GROWTH_FACTOR = 2;

    private @Nullable Object[] storages = new Object[FIRST_CAPACITY];
    private byte[] kinds = new byte[FIRST_CAPACITY];
    private int depth;

    /// Returns the number of entries.
    public int depth() {
        return depth;
    }

    /// Protects `storage`, an operand that code between its read and its last use could release (R3): pushes it, then
    /// adds a holder. Does nothing for `null`, an unused sum-type slot.
    public void protect(@Nullable ColumnStorage storage) {
        RuntimeHooks.reach(RuntimeHooks.PROTECT);
        if (storage == null) {
            return;
        }
        if (depth == storages.length) {
            grow();
        }
        storages[depth] = storage;
        kinds[depth] = COUNTING;
        depth++;
        storage.addHolder();
    }

    private void grow() {
        RuntimeHooks.reach(RuntimeHooks.ALLOCATION);
        var grownCapacity = storages.length * GROWTH_FACTOR;
        var grownStorages = new Object[grownCapacity];
        var grownKinds = new byte[grownCapacity];
        System.arraycopy(storages, 0, grownStorages, 0, depth);
        System.arraycopy(kinds, 0, grownKinds, 0, depth);
        storages = grownStorages;
        kinds = grownKinds;
    }

    /// Pops and undoes the entries above `targetDepth`, the most recent first, each popped before it is undone. Does
    /// nothing if the stack is at or below that depth already, so that every exit of an operation may unwind.
    public void unwindTo(int targetDepth) {
        RuntimeHooks.reach(RuntimeHooks.UNWIND);
        while (depth > targetDepth) {
            depth--;
            var storage = (ColumnStorage) storages[depth];
            storages[depth] = null;
            ColumnStorage.release(storage);
        }
    }

    /// Returns the storage of entry `index`, counted from the bottom; for the runtime's checks.
    public @Nullable Object storageAt(int index) {
        return storages[index];
    }

    /// Returns the kind of entry `index`, counted from the bottom: [#COUNTING]; for the runtime's checks.
    public byte kindAt(int index) {
        return kinds[index];
    }
}
