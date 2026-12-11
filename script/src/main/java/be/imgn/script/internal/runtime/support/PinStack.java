package be.imgn.script.internal.runtime.support;

import java.util.Arrays;
import org.jspecify.annotations.Nullable;

/// The pin stack of a VM (milestone 5 design 3.2), with the arena of scoped function values (milestone 6 design
/// F11): every pin, loan, counting protection and scoped value of the running calls, so that each loop or
/// operation undoes its own at its end, and a host entry undoes those of the calls a trap unwound.
///
/// Generated code reads the [#depth()] into a hidden local before a loop or an operation that will push
/// entries, pushes them, and unwinds to that depth at every end of the loop or operation ([#unwindTo(int)]). An
/// entry is a counted object and what its push did:
///
/// - a **pin** ([#pin(ColumnStorage)], [#pin(MapStorage)]) incremented a storage's `pins`: a `for var` loop
///   whose path passes through the storage;
/// - a **loan** incremented a storage's `lends`: a protection of a pinned storage, which then traps every
///   change (3.1 rule 5);
/// - a **counting protection** incremented the `holders` of a storage or a function value, so undoing it is a
///   release (design 2.3, R3, F2);
/// - a **scoped** entry ([#pushScoped(FunctionSlot)]) took an object of the **arena**, a stack of reusable
///   function values beside the pin stack: popping it sets the arena's top back to that object's index and
///   clears its reference captures, so that the arena keeps nothing alive.
///
/// Each push grows whatever must grow first and changes the counted object last, with no call or allocation
/// between, and each pop removes the entry before it undoes it (R8): an `Error` can never leave a change
/// without its entry, nor make an outer unwinding undo an entry twice. The VM loads its pin stack as a linkage
/// entry; between calls from the host it is empty, and so is the arena. Each method that takes a counted object
/// has an overload per class, which generated code calls with the class it holds.
///
/// In **checking mode**, the mode of the VMs of an engine built with the borrow checker (plan refinement 9),
/// the arena never reuses an object: each push takes a fresh one, and a popped one is poisoned (F11 rule 8), so
/// that any use of it after its call fails loudly.
public final class PinStack {

    /// The kind of an entry that incremented `holders`.
    public static final byte COUNTING = 0;

    /// The kind of an entry that incremented `lends`.
    public static final byte LENDING = 1;

    /// The kind of an entry that incremented `pins`.
    public static final byte PINNING = 2;

    /// The kind of an entry that took an object of the arena.
    public static final byte SCOPED = 3;

    /// The number of entries the arrays hold at first; they double each time a push finds them full.
    private static final int FIRST_CAPACITY = 16;

    /// How many times larger full arrays grow.
    private static final int GROWTH_FACTOR = 2;

    private final boolean checking;
    private @Nullable Counted[] entries = new Counted[FIRST_CAPACITY];
    private byte[] kinds = new byte[FIRST_CAPACITY];
    private int depth;
    private @Nullable FunctionValue[] arena = new FunctionValue[FIRST_CAPACITY];
    private int arenaTop;

    /// Creates the pin stack of a VM whose arena reuses its objects.
    public PinStack() {
        this(false);
    }

    /// Creates the pin stack of a VM, in checking mode if `checking`.
    public PinStack(boolean checking) {
        this.checking = checking;
    }

    /// Returns the number of entries.
    public int depth() {
        return depth;
    }

    /// Returns the number of arena objects taken: the number of scoped entries.
    public int arenaTop() {
        return arenaTop;
    }

    /// Returns whether the arena never reuses an object and poisons popped ones.
    public boolean isChecking() {
        return checking;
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

    /// Protects `value`, an operand that code between its read and its last use could release (R3, F2, F6):
    /// pushes it, then adds a holder, if it is mortal; does nothing for an immortal or scoped value, nor for
    /// `null`.
    ///
    /// @throws AssertionError if the value was released, or, in checking mode, popped from the arena
    public void protect(@Nullable FunctionValue value) {
        RuntimeHooks.reach(RuntimeHooks.PROTECT);
        if (value == null) {
            return;
        }
        if (value.isCounted()) {
            push(value, COUNTING);
            value.addProtection();
        } else {
            value.checkUncountedProtection();
        }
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

    /// Returns a scoped value of `slot` (design F11 rule 2): first grows whatever must grow (the pin stack, the
    /// arena, the arena's next object and its capture arrays), so that an `OutOfMemoryError` changes nothing;
    /// then pushes a [#SCOPED] entry; then takes the arena's next object and makes it the scoped value of
    /// `slot`, whose captures generated code writes with the `init` methods of [FunctionValue] before the call
    /// it is an argument of.
    public FunctionValue pushScoped(FunctionSlot slot) {
        RuntimeHooks.reach(RuntimeHooks.SCOPED);
        if (depth == entries.length) {
            grow();
        }
        var index = arenaTop;
        var value = fittedArenaObject(index, slot);
        entries[depth] = value;
        kinds[depth] = SCOPED;
        depth++;
        arenaTop = index + 1;
        value.takeScoped(slot, index);
        return value;
    }

    /// Returns the arena object at `index`, allocated if there is none or in checking mode, with capture arrays
    /// large enough for `slot`'s layout; grows the arena first if it is full.
    private FunctionValue fittedArenaObject(int index, FunctionSlot slot) {
        if (index == arena.length) {
            RuntimeHooks.reach(RuntimeHooks.ALLOCATION);
            arena = Arrays.copyOf(arena, arena.length * GROWTH_FACTOR);
        }
        var value = arena[index];
        if (value == null || checking) {
            RuntimeHooks.reach(RuntimeHooks.ALLOCATION);
            var created = FunctionValue.arenaObject(slot);
            arena[index] = created;
            return created;
        }
        value.fitCaptures(slot.layout());
        return value;
    }

    /// Pushes the entry `counted` of `kind`, growing the arrays first if they are full.
    private void push(Counted counted, byte kind) {
        if (depth == entries.length) {
            grow();
        }
        entries[depth] = counted;
        kinds[depth] = kind;
        depth++;
    }

    private void grow() {
        RuntimeHooks.reach(RuntimeHooks.ALLOCATION);
        var grownCapacity = entries.length * GROWTH_FACTOR;
        var grownEntries = new Counted[grownCapacity];
        var grownKinds = new byte[grownCapacity];
        System.arraycopy(entries, 0, grownEntries, 0, depth);
        System.arraycopy(kinds, 0, grownKinds, 0, depth);
        entries = grownEntries;
        kinds = grownKinds;
    }

    /// Pops and undoes the entries above `targetDepth`, the most recent first, each popped before it is undone:
    /// a pin or a loan is removed, a counting protection released, a scoped value given back to the arena. Does
    /// nothing if the stack is at or below that depth already, so that every exit of a loop or an operation may
    /// unwind.
    public void unwindTo(int targetDepth) {
        RuntimeHooks.reach(RuntimeHooks.UNWIND);
        while (depth > targetDepth) {
            depth--;
            var entry = entries[depth];
            entries[depth] = null;
            switch (kinds[depth]) {
                case PINNING -> ((Storage) entry).removePin();
                case LENDING -> ((Storage) entry).removeLend();
                case SCOPED -> popScoped((FunctionValue) entry);
                default -> releaseProtected(entry);
            }
        }
    }

    /// Releases `counted`, whose counting protection an unwinding undoes, through its class's release.
    private static void releaseProtected(@Nullable Counted counted) {
        if (counted instanceof FunctionValue value) {
            FunctionValue.release(value);
        } else if (counted instanceof MapStorage map) {
            MapStorage.release(map);
        } else {
            ColumnStorage.release((ColumnStorage) counted);
        }
    }

    /// Gives `value`, the object of a popped scoped entry, back to the arena: the arena's top becomes its
    /// index, and its reference captures are cleared, or, in checking mode, it is poisoned.
    private void popScoped(FunctionValue value) {
        arenaTop = value.arenaIndex();
        if (checking) {
            value.poison(new Throwable("the arena entry was popped here"));
        } else {
            value.clearReferenceCaptures();
        }
    }

    /// Returns the counted object of entry `index`, counted from the bottom; for the runtime's checks.
    public @Nullable Counted entryAt(int index) {
        return entries[index];
    }

    /// Returns the kind of entry `index`, counted from the bottom: [#COUNTING], [#LENDING], [#PINNING] or
    /// [#SCOPED]; for the runtime's checks.
    public byte kindAt(int index) {
        return kinds[index];
    }
}
