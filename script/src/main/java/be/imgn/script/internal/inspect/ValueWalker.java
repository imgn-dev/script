package be.imgn.script.internal.inspect;

import be.imgn.script.internal.layout.ColumnLayout;
import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.runtime.support.ColumnStorage;
import be.imgn.script.internal.runtime.support.MapStorage;
import be.imgn.script.internal.runtime.support.Storage;
import be.imgn.script.internal.save.ScalarSource;
import be.imgn.script.internal.save.StorageScalars;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.BuiltinVariants;
import be.imgn.script.internal.semantics.CollectionType;
import be.imgn.script.internal.semantics.MapType;
import be.imgn.script.internal.semantics.OptionType;
import be.imgn.script.internal.semantics.ResultType;
import be.imgn.script.internal.semantics.StructType;
import be.imgn.script.internal.semantics.SumType;
import be.imgn.script.internal.semantics.Type;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/// Visits a value of a semantic type from its scalars, recursively (milestone 9 design 2.3): a struct by its fields
/// in declaration order, a sum type, an `Option` or a `Result` by its variant's fields, a collection by its elements,
/// or a map's live entries in insertion order. It finds each part's scalars through the type's layout (milestone 4
/// design 7.1), by field and variant, and reads them with the save's readers ([ScalarSource]), so it reads values as
/// a save does, never by a physical slot alone. It runs no script code.
///
/// A value is named by its **slots**: the position, in its source, of each scalar of its type's layout, in layout
/// order. The walker keeps what it computes of each type, and reuses one buffer of slots and one reader of storage
/// columns per nesting level, so that walking a value of a type it walked before allocates nothing (design 3.3):
/// change notifications walk every watched value at the end of each outermost host operation. The walk
/// recurses through a value's fields and variants, whose depth its type bounds, and through its collections
/// unless the visitor defers them ([ValueVisitor#defersCollection]), as a visitor without a depth limit must.
/// One walker serves the types of one installation; it is used on one thread, one walk at a time.
public final class ValueWalker {

    /// The buffer of a level no value reached yet.
    private static final int[] NO_SLOTS = new int[0];

    private final Layouts layouts = new Layouts();

    /// The offset of each field's scalars in the layout of each struct type walked, then the scalar count. Looked
    /// up only.
    private final Map<Type, int[]> fieldOffsets = new HashMap<>();

    /// The variants of each sum, `Option` and `Result` type walked. Looked up only.
    private final Map<Type, Variants> variants = new HashMap<>();

    /// The columns of each collection type walked. Looked up only.
    private final Map<Type, Columns> columns = new HashMap<>();

    /// The slots of the value at each nesting level.
    private int[][] slotBuffers = new int[0][];

    /// The reader of the storage of the collection at each nesting level.
    private StorageScalars[] storageReaders = new StorageScalars[0];

    /// Visits, with `visitor`, the value of type `type` whose scalars are at `slots` of entry `entry` in `source`.
    public void walk(Type type, ScalarSource source, int[] slots, int entry, ValueVisitor visitor) {
        try {
            visit(type, source, slots, entry, 0, visitor);
        } finally {
            // The readers would otherwise keep the columns of the storages walked, and what they hold, reachable.
            for (var reader : storageReaders) {
                reader.clear();
            }
        }
    }

    /// Visits, with `visitor`, the collection of type `type` whose storage is `storage`, as [#walk] visits a value
    /// of that type: the walk of a collection `visitor` deferred ([ValueVisitor#defersCollection]).
    public void walkCollection(CollectionType type, Storage storage, ValueVisitor visitor) {
        try {
            visitStorage(type, storage, 0, visitor);
        } finally {
            for (var reader : storageReaders) {
                reader.clear();
            }
        }
    }

    /// Returns the layouts of the types this walker reads.
    public Layouts layouts() {
        return layouts;
    }

    private void visit(Type type, ScalarSource source, int[] slots, int entry, int depth, ValueVisitor visitor) {
        switch (type) {
            case BuiltinType.I32 -> visitor.visitInt(source.intAt(slots[0], entry));
            case BuiltinType.I64 -> visitor.visitLong(source.longAt(slots[0], entry));
            case BuiltinType.F32 -> visitor.visitFloat(source.floatAt(slots[0], entry));
            case BuiltinType.BOOL -> visitor.visitBool(source.boolAt(slots[0], entry));
            case BuiltinType.UNIT -> visitor.visitUnit();
            case StructType struct -> visitStruct(struct, source, slots, entry, depth, visitor);
            case SumType _, OptionType _, ResultType _ -> visitVariant(type, source, slots, entry, depth, visitor);
            case CollectionType collection ->
                visitCollection(collection, source.referenceAt(slots[0], entry), depth, visitor);
            default -> visitor.visitReference(type, source.referenceAt(slots[0], entry));
        }
    }

    private void visitStruct(
            StructType struct, ScalarSource source, int[] slots, int entry, int depth, ValueVisitor visitor) {
        if (depth >= visitor.maxDepth()) {
            visitor.visitElided();
            return;
        }
        var fields = struct.symbol().fields();
        var offsets = fieldOffsetsOf(struct);
        visitor.enterStruct(struct);
        for (var index = 0; index < fields.size(); index++) {
            var count = offsets[index + 1] - offsets[index];
            var fieldSlots = slotBuffer(depth + 1, count);
            System.arraycopy(slots, offsets[index], fieldSlots, 0, count);
            var field = fields.get(index);
            visitor.enterField(index, field.name());
            visit(field.type(), source, fieldSlots, entry, depth + 1, visitor);
        }
        visitor.exitStruct(struct);
    }

    private void visitVariant(Type type, ScalarSource source, int[] slots, int entry, int depth, ValueVisitor visitor) {
        if (depth >= visitor.maxDepth()) {
            visitor.visitElided();
            return;
        }
        var shape = variantsOf(type);
        var tag = source.intAt(slots[0], entry);
        if (tag >= shape.fieldTypes.length) {
            throw new IllegalStateException(
                    "a value of " + type.displayName() + " has the tag " + tag + ", which is no variant");
        }
        visitor.enterVariant(type, tag);
        var fieldTypes = shape.fieldTypes[tag];
        for (var index = 0; index < fieldTypes.length; index++) {
            var layoutSlots = shape.fieldSlots[tag][index];
            var fieldSlots = slotBuffer(depth + 1, layoutSlots.length);
            for (var position = 0; position < layoutSlots.length; position++) {
                fieldSlots[position] = slots[layoutSlots[position]];
            }
            visitor.enterField(index, shape.fieldNames[tag][index]);
            visit(fieldTypes[index], source, fieldSlots, entry, depth + 1, visitor);
        }
        visitor.exitVariant(type, tag);
    }

    private void visitCollection(CollectionType type, @Nullable Object reference, int depth, ValueVisitor visitor) {
        if (reference == null) {
            visitor.visitReference(type, null);
        } else if (!(reference instanceof Storage storage && visitor.defersCollection(type, storage))) {
            enterCollection(type, reference, depth, visitor);
        }
    }

    /// Visits a collection the visitor does not defer.
    private void enterCollection(CollectionType type, Object reference, int depth, ValueVisitor visitor) {
        if (depth >= visitor.maxDepth()) {
            visitor.visitElided();
            return;
        }
        if (reference instanceof Storage storage) {
            visitStorage(type, storage, depth, visitor);
        } else {
            // A constant's folded empty collection, which stands for the installation's empty storage.
            visitor.enterCollection(type, 0);
            visitor.exitCollection(type, 0, 0);
        }
    }

    private void visitStorage(CollectionType type, Storage storage, int depth, ValueVisitor visitor) {
        var shape = columnsOf(type);
        switch (storage) {
            case ColumnStorage list -> visitElements(type, list, shape, depth, visitor);
            case MapStorage map -> visitEntries((MapType) type, map, shape, depth, visitor);
        }
    }

    private void visitElements(
            CollectionType type, ColumnStorage list, Columns shape, int depth, ValueVisitor visitor) {
        var reader = storageReader(depth + 1, list, shape.layout);
        var length = list.length();
        var visited = 0;
        visitor.enterCollection(type, length);
        while (visited < length && visitor.visitsEntry(visited)) {
            visitor.enterEntry(visited);
            visit(type.elementType(), reader, shape.keySlots, visited, depth + 1, visitor);
            visited++;
        }
        visitor.exitCollection(type, length, visited);
    }

    private void visitEntries(MapType type, MapStorage map, Columns shape, int depth, ValueVisitor visitor) {
        var reader = storageReader(depth + 1, map, shape.layout);
        var length = map.length();
        var visited = 0;
        visitor.enterCollection(type, length);
        // The visitor is asked for an entry before the removed entries in front of it are skipped, each of which
        // it is asked for too: a map mostly removed costs no more than the visitor allows.
        var entry = 0;
        while (visited < length && visitor.visitsEntry(visited)) {
            entry = nextLiveEntry(map, entry, visitor);
            if (entry < 0) {
                break;
            }
            visitor.enterEntry(visited);
            visit(type.keyType(), reader, shape.keySlots, entry, depth + 1, visitor);
            visitor.enterMapValue();
            visit(type.valueType(), reader, shape.valueSlots, entry, depth + 1, visitor);
            visited++;
            entry++;
        }
        visitor.exitCollection(type, length, visited);
    }

    /// Returns the first live entry of `map` from `entry` on, one that exists, asking `visitor` for each removed
    /// entry skipped; or -1 once it answers `false`.
    private static int nextLiveEntry(MapStorage map, int entry, ValueVisitor visitor) {
        var next = entry;
        while (!map.isLive(next)) {
            if (!visitor.skipsRemovedEntry()) {
                return -1;
            }
            next++;
        }
        return next;
    }

    /// Returns the buffer of slots of nesting level `level`, with room for at least `count` slots.
    private int[] slotBuffer(int level, int count) {
        if (level >= slotBuffers.length) {
            var formerLength = slotBuffers.length;
            slotBuffers = Arrays.copyOf(slotBuffers, level + 1);
            Arrays.fill(slotBuffers, formerLength, slotBuffers.length, NO_SLOTS);
        }
        if (slotBuffers[level].length < count) {
            slotBuffers[level] = new int[count];
        }
        return slotBuffers[level];
    }

    /// Returns the reader of storage columns of nesting level `level`, pointed at `storage`.
    private StorageScalars storageReader(int level, Storage storage, ColumnLayout layout) {
        if (level >= storageReaders.length) {
            var grown = Arrays.copyOf(storageReaders, level + 1);
            for (var index = storageReaders.length; index < grown.length; index++) {
                grown[index] = new StorageScalars();
            }
            storageReaders = grown;
        }
        var reader = storageReaders[level];
        reader.readFrom(storage, layout);
        return reader;
    }

    /// Returns the offset of each field's scalars in the layout of `struct`, then its scalar count.
    private int[] fieldOffsetsOf(StructType struct) {
        var known = fieldOffsets.get(struct);
        if (known != null) {
            return known;
        }
        var fields = struct.symbol().fields();
        var offsets = new int[fields.size() + 1];
        for (var index = 0; index < fields.size(); index++) {
            offsets[index + 1] =
                    offsets[index] + layouts.layoutOf(fields.get(index).type()).scalarCount();
        }
        fieldOffsets.put(struct, offsets);
        return offsets;
    }

    private Variants variantsOf(Type type) {
        var known = variants.get(type);
        if (known != null) {
            return known;
        }
        var computed = Variants.of(type, layouts);
        variants.put(type, computed);
        return computed;
    }

    private Columns columnsOf(CollectionType type) {
        var known = columns.get(type);
        if (known != null) {
            return known;
        }
        var computed = Columns.of(type, layouts);
        columns.put(type, computed);
        return computed;
    }

    /// The variants of a sum type, an `Option` or a `Result`, by tag: the type, the name and the layout slots of each
    /// of their fields, in declaration order.
    private static final class Variants {

        private final Type[][] fieldTypes;
        private final String[][] fieldNames;
        private final int[][][] fieldSlots;

        private Variants(Type[][] fieldTypes, String[][] fieldNames, int[][][] fieldSlots) {
            this.fieldTypes = fieldTypes;
            this.fieldNames = fieldNames;
            this.fieldSlots = fieldSlots;
        }

        static Variants of(Type type, Layouts layouts) {
            var count = BuiltinVariants.variantCount(type);
            var types = new Type[count][];
            var names = new String[count][];
            var slots = new int[count][][];
            for (var tag = 0; tag < count; tag++) {
                var fields = BuiltinVariants.fieldsOf(type, tag);
                types[tag] = new Type[fields.size()];
                names[tag] = new String[fields.size()];
                slots[tag] = new int[fields.size()][];
                for (var index = 0; index < fields.size(); index++) {
                    types[tag][index] = fields.get(index).type();
                    names[tag][index] = fields.get(index).name();
                    var layoutSlots = layouts.fieldSlots(type, tag, index);
                    slots[tag][index] =
                            layoutSlots.stream().mapToInt(Integer::intValue).toArray();
                }
            }
            return new Variants(types, names, slots);
        }
    }

    /// The columns of the storages of a collection type, and the slots of an element's scalars among them (a map
    /// entry's key, then its value).
    private static final class Columns {

        private final ColumnLayout layout;
        private final int[] keySlots;
        private final int[] valueSlots;

        private Columns(ColumnLayout layout, int[] keySlots, int[] valueSlots) {
            this.layout = layout;
            this.keySlots = keySlots;
            this.valueSlots = valueSlots;
        }

        static Columns of(CollectionType type, Layouts layouts) {
            if (type instanceof MapType map) {
                var layout = ColumnLayout.ofMap(map, layouts);
                var keyCount = layout.keyColumns();
                var valueCount = layout.columns().size() - keyCount;
                return new Columns(layout, consecutive(0, keyCount), consecutive(keyCount, valueCount));
            }
            var layout = ColumnLayout.of(type.elementType(), layouts);
            return new Columns(layout, consecutive(0, layout.columns().size()), new int[0]);
        }

        private static int[] consecutive(int from, int count) {
            var slots = new int[count];
            for (var index = 0; index < count; index++) {
                slots[index] = from + index;
            }
            return slots;
        }
    }
}
