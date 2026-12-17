package be.imgn.script.internal.inspect;

import static java.util.Objects.requireNonNull;

import be.imgn.script.internal.runtime.support.Storage;
import be.imgn.script.internal.save.ScalarSource;
import be.imgn.script.internal.semantics.CollectionType;
import be.imgn.script.internal.semantics.StructType;
import be.imgn.script.internal.semantics.Type;
import java.util.Arrays;
import org.jspecify.annotations.Nullable;

/// The last compared value of one watch (milestone 9 design 3.3): the value flattened into a `long[]` of primitive
/// bits, with each variant's tag and each collection's length, and an `Object[]` of references, in the order the
/// walker visits them. Since the walk of a type is fixed, two values of one type are the same exactly when their
/// flattenings are equal.
///
/// **Collections.** A collection's part of the flattening is the number of its storage, in the order the comparison
/// meets storages; each storage is flattened once, after the parts met before it, from a work list. A comparison
/// thus costs what the storages reachable from the value hold, each counted once however many parts share it, and
/// never recursion as deep as the value's nesting. The numbering also compares how storages are shared: a value
/// rebuilt with the same elements but other sharing (`[a, a]` where it was `[a, b]`, `a` and `b` equal) is reported
/// as changed. Storages are told apart by identity, and none is kept once the comparison is done.
///
/// [#compareAndStore] compares a value with the capture and stores it in the same pass: equal positions are left as
/// they are, so an unchanged value allocates nothing; from the first difference on, positions are overwritten, and
/// the buffers grow only when the value has more of them, and shrink, with the storage table, when a comparison
/// uses under a quarter of them, so that the capture keeps room for its last value, not its largest. Sameness is
/// the design's: bit patterns for an `f32`, NaN equal to itself and `-0.0` different from `0.0`; `equals` for
/// strings; identity for Java objects, function values and subscriptions. The capture always holds the value of
/// its last comparison, and references past it are cleared, so it never keeps what a former value held
/// reachable, an old installation's function values included.
public final class ValueCapture implements ValueVisitor {

    /// The positions a new capture has room for before its buffers grow.
    private static final int INITIAL_CAPACITY = 4;

    /// The fraction of a buffer or table under which a comparison's use shrinks it: a quarter, so that a value that
    /// keeps its size never reallocates, and one that shrank for good is not kept at its largest past size.
    private static final int SPARSE_FRACTION = 4;

    /// The number that stands for a collection whose storage is `null`.
    private static final int NO_STORAGE = -1;

    /// The storages the comparison running met, numbered; empty between comparisons.
    private final StorageNumbers storages = new StorageNumbers();

    private long[] bits = new long[INITIAL_CAPACITY];
    private @Nullable Object[] references = new Object[INITIAL_CAPACITY];

    /// How many positions of each buffer the stored value fills.
    private int bitCount;

    private int referenceCount;

    /// Whether a value is stored: false before the first comparison and while the watched value is absent.
    private boolean present;

    /// The positions the comparison running has reached.
    private int bitCursor;

    private int referenceCursor;

    /// Whether the comparison running found a difference.
    private boolean differs;

    /// Compares the value of type `type` whose scalars are at `slots` of entry `entry` in `source`, read with
    /// `walker`, with the stored value, stores it, and returns whether it differs: always when no value was stored.
    public boolean compareAndStore(ValueWalker walker, Type type, ScalarSource source, int[] slots, int entry) {
        bitCursor = 0;
        referenceCursor = 0;
        differs = !present;
        try {
            walker.walk(type, source, slots, entry, this);
            // Each storage met is numbered and walked once, in the order met: a work list, not recursion.
            for (var next = 0; next < storages.size(); next++) {
                walker.walkCollection(storages.typeAt(next), storages.storageAt(next), this);
            }
        } finally {
            storages.clear();
        }
        differs |= bitCursor != bitCount || referenceCursor != referenceCount;
        Arrays.fill(references, referenceCursor, Math.max(referenceCount, referenceCursor), null);
        bitCount = bitCursor;
        referenceCount = referenceCursor;
        shrinkBuffers();
        present = true;
        return differs;
    }

    /// Forgets the stored value, the watched value being absent, and returns whether one was stored: an absent value
    /// differs from a present one, and once from the last.
    public boolean clear() {
        var wasPresent = present;
        Arrays.fill(references, 0, referenceCount, null);
        bitCount = 0;
        referenceCount = 0;
        shrinkBuffers();
        present = false;
        return wasPresent;
    }

    /// Returns the positions and buckets the capture has room for, its buffers' and its storage table's: what it
    /// keeps allocated between comparisons.
    public int capacity() {
        return bits.length + references.length + storages.capacity();
    }

    @Override
    public int maxDepth() {
        return Integer.MAX_VALUE;
    }

    @Override
    public boolean visitsEntry(int index) {
        return true;
    }

    @Override
    public boolean skipsRemovedEntry() {
        return true;
    }

    /// Defers every collection: its storage's number, in the order the comparison met storages, stands for it, and
    /// a storage met for the first time is walked after the value's other parts ([#compareAndStore]).
    @Override
    public boolean defersCollection(CollectionType type, Storage storage) {
        putBits(storages.numberOf(type, storage));
        return true;
    }

    @Override
    public void visitInt(int value) {
        putBits(value);
    }

    @Override
    public void visitLong(long value) {
        putBits(value);
    }

    @Override
    public void visitFloat(float value) {
        // The canonical NaN, so that every NaN is the same value, while -0.0 keeps its own bits.
        putBits(Float.floatToIntBits(value));
    }

    @Override
    public void visitBool(boolean value) {
        putBits(value ? 1 : 0);
    }

    @Override
    public void visitUnit() {
        // `()` has one value.
    }

    @Override
    public void visitReference(Type type, @Nullable Object value) {
        if (type instanceof CollectionType) {
            // A collection whose storage is null: a number no storage has.
            putBits(NO_STORAGE);
            return;
        }
        if (referenceCursor < referenceCount && isStoredAt(referenceCursor, value)) {
            referenceCursor++;
            return;
        }
        differs = true;
        if (referenceCursor == references.length) {
            references = Arrays.copyOf(references, references.length * 2);
        }
        references[referenceCursor] = value;
        referenceCursor++;
    }

    @Override
    public void visitElided() {
        throw new IllegalStateException("a capture compares a value at any depth");
    }

    @Override
    public void enterStruct(StructType type) {
        // A struct is its fields.
    }

    @Override
    public void enterField(int index, String name) {
        // A field is its scalars.
    }

    @Override
    public void exitStruct(StructType type) {
        // Nothing follows a struct's fields.
    }

    @Override
    public void enterVariant(Type type, int tag) {
        putBits(tag);
    }

    @Override
    public void exitVariant(Type type, int tag) {
        // Nothing follows a variant's fields.
    }

    @Override
    public void enterCollection(CollectionType type, int length) {
        putBits(length);
    }

    @Override
    public void enterEntry(int index) {
        // An entry is its scalars.
    }

    @Override
    public void enterMapValue() {
        // A map entry's value follows its key.
    }

    @Override
    public void exitCollection(CollectionType type, int length, int visited) {
        // Nothing follows a collection's entries.
    }

    private void putBits(long value) {
        if (bitCursor < bitCount && bits[bitCursor] == value) {
            bitCursor++;
            return;
        }
        differs = true;
        if (bitCursor == bits.length) {
            bits = Arrays.copyOf(bits, bits.length * 2);
        }
        bits[bitCursor] = value;
        bitCursor++;
    }

    /// Shrinks each buffer the stored value uses under a quarter of, so that the capture keeps room for the
    /// value of its last comparison, not for the largest it ever held. Positions past the value hold nothing.
    private void shrinkBuffers() {
        if (isSparse(bits.length, bitCount)) {
            bits = Arrays.copyOf(bits, roomFor(bitCount));
        }
        if (isSparse(references.length, referenceCount)) {
            references = Arrays.copyOf(references, roomFor(referenceCount));
        }
    }

    /// Returns whether a buffer of `length` positions of which a comparison used `used` is sparse enough to shrink.
    private static boolean isSparse(int length, int used) {
        return length > INITIAL_CAPACITY && used < length / SPARSE_FRACTION;
    }

    /// Returns the positions a buffer shrunk to `used` positions keeps: twice them, so that it does not grow again
    /// at once.
    private static int roomFor(int used) {
        return Math.max(INITIAL_CAPACITY, used * 2);
    }

    /// Returns whether the reference stored at `index` and `current` are the same value: equal strings, or the same
    /// object.
    private boolean isStoredAt(int index, @Nullable Object current) {
        if (references[index] instanceof String text) {
            return current instanceof String other && text.equals(other);
        }
        return isSameObject(references[index], current);
    }

    /// Returns whether `first` and `second` are the same object. Identity, not `equals`, is the sameness wanted: a
    /// Java object, a function value or a subscription is the same only as itself, and a host class's `equals`
    /// called here would run host code at the end of host calls and miss a replacement by an equal object.
    @SuppressWarnings("ReferenceEquality")
    private static boolean isSameObject(@Nullable Object first, @Nullable Object second) {
        return first == second;
    }

    /// The storages one comparison met, each numbered once, in the order met, with the type it was met as: an
    /// open-addressing table keyed by identity, which keeps its arrays from one comparison to the next, so that
    /// numbering the storages of an unchanged value allocates nothing.
    private static final class StorageNumbers {

        private static final int INITIAL_TABLE_SIZE = 16;

        /// The storages by number.
        private @Nullable Storage[] storages = new Storage[INITIAL_CAPACITY];

        private @Nullable CollectionType[] types = new CollectionType[INITIAL_CAPACITY];

        private int count;

        /// The table: a storage, or `null` for a free bucket; its size a power of two, at most half full.
        private @Nullable Storage[] keys = new Storage[INITIAL_TABLE_SIZE];

        /// The number of the storage in the same bucket of [#keys].
        private int[] numbers = new int[INITIAL_TABLE_SIZE];

        /// Returns the number of `storage`, met as a collection of type `type`, numbering it if it is new.
        int numberOf(CollectionType type, Storage storage) {
            var mask = keys.length - 1;
            var bucket = System.identityHashCode(storage) & mask;
            for (var key = keys[bucket]; key != null; key = keys[bucket]) {
                if (key == storage) {
                    return numbers[bucket];
                }
                bucket = (bucket + 1) & mask;
            }
            var number = count;
            if (number == storages.length) {
                storages = Arrays.copyOf(storages, number * 2);
                types = Arrays.copyOf(types, number * 2);
            }
            storages[number] = storage;
            types[number] = type;
            count++;
            keys[bucket] = storage;
            numbers[bucket] = number;
            if (count * 2 > keys.length) {
                rehash(keys.length * 2);
            }
            return number;
        }

        int size() {
            return count;
        }

        int capacity() {
            return storages.length + keys.length;
        }

        Storage storageAt(int number) {
            return requireNonNull(storages[number]);
        }

        CollectionType typeAt(int number) {
            return requireNonNull(types[number]);
        }

        /// Forgets every storage, so that the capture keeps none reachable: empties the buckets of the
        /// storages this comparison numbered, not the whole table, and shrinks the table and the arrays when
        /// this comparison used under a quarter of them, so that a comparison costs what its value holds now,
        /// not its largest past value.
        void clear() {
            var used = count;
            var mask = keys.length - 1;
            for (var number = 0; number < used; number++) {
                var storage = storages[number];
                // Not stopping at an empty bucket: the buckets of storages numbered before were emptied already.
                var bucket = System.identityHashCode(storage) & mask;
                while (keys[bucket] != storage) {
                    bucket = (bucket + 1) & mask;
                }
                keys[bucket] = null;
                storages[number] = null;
                types[number] = null;
            }
            count = 0;
            if (keys.length > INITIAL_TABLE_SIZE && used < keys.length / (2 * SPARSE_FRACTION)) {
                // Twice the room the storages need at most half full, a power of two under half the old size.
                var size = Math.max(INITIAL_TABLE_SIZE, Integer.highestOneBit(used * 2) * 2);
                keys = new Storage[size];
                numbers = new int[size];
            }
            if (isSparse(storages.length, used)) {
                storages = new Storage[roomFor(used)];
                types = new CollectionType[roomFor(used)];
            }
        }

        private void rehash(int size) {
            keys = new Storage[size];
            numbers = new int[size];
            var mask = size - 1;
            for (var number = 0; number < count; number++) {
                var storage = requireNonNull(storages[number]);
                var bucket = System.identityHashCode(storage) & mask;
                while (keys[bucket] != null) {
                    bucket = (bucket + 1) & mask;
                }
                keys[bucket] = storage;
                numbers[bucket] = number;
            }
        }
    }
}
