package be.imgn.script.internal.save;

import be.imgn.script.internal.layout.Limits;
import be.imgn.script.internal.runtime.support.RuntimeHooks;
import java.util.Arrays;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// Reads sequences of values (milestone 7 design 4.3, FMT4, FMT5) with an explicit work list of at most
/// [Limits#MAX_NESTING] frames, one per containing type, which the type table's check bounds (V5): a struct as
/// the sequences of its fields, a sum type, an `Option` or a `Result` as its tag column and then the sequences
/// of the variants some value selects, a leaf type as one column. Each column is checked (V2, V3, V11, V12) before
/// a [SequenceListener] receives it whole.
///
/// The work follows the bytes: a sequence of no values reports its begin and its end only, without entering its
/// type, and a variant no value selects is not entered, so a value costs the work of its bytes, never of its
/// type's leaves. A frame keeps its variants' counts in an array allocated once per depth, so reading allocates
/// only the columns.
final class SequenceReader {

    private static final int BOOL_WIDTH = 1;

    /// The tag of `None` in an `Option`.
    private static final int NONE_TAG = 1;

    private final SaveInput input;
    private final SavedSchema schema;
    private final ObjectTable objects;
    private final Frame[] frames = new Frame[Limits.MAX_NESTING];
    private int height;

    SequenceReader(SaveInput input, SavedSchema schema, ObjectTable objects) {
        this.input = input;
        this.schema = schema;
        this.objects = objects;
    }

    /// Reads the sequence of `count` values of the type `type` into `listener`.
    void read(int type, int count, SequenceListener listener) {
        height = 0;
        begin(type, count, listener);
        while (height > 0) {
            var frame = frames[height - 1];
            if (frame.variants) {
                stepVariants(frame, listener);
            } else {
                stepStruct(frame, listener);
            }
        }
    }

    private void stepStruct(Frame frame, SequenceListener listener) {
        var fields = ((SavedType.Struct) schema.type(frame.type)).fields();
        if (frame.next < fields.size()) {
            var field = fields.get(frame.next);
            input.context().setField(field.name(), frame.next);
            frame.next++;
            begin(field.type(), frame.count, listener);
        } else {
            height--;
            listener.endSequence();
        }
    }

    private void stepVariants(Frame frame, SequenceListener listener) {
        var type = schema.type(frame.type);
        if (frame.variant >= 0) {
            var fields = variantFields(type, frame.variant);
            if (frame.next < fieldCount(fields, type, frame.variant)) {
                var fieldType = fieldType(fields, type, frame.variant, frame.next);
                var fieldName = fields == null ? null : fields.get(frame.next).name();
                input.context().setField(fieldName, frame.next);
                frame.next++;
                begin(fieldType, frame.variantCounts()[frame.variant], listener);
                return;
            }
        }
        var variant = frame.variant + 1;
        while (variant < frame.variantCount && frame.variantCounts()[variant] == 0) {
            variant++;
        }
        if (variant < frame.variantCount) {
            frame.variant = variant;
            frame.next = 0;
            listener.beginVariant(variant, frame.variantCounts()[variant]);
        } else {
            height--;
            listener.endSequence();
        }
    }

    /// Begins the sequence of `count` values of `type`: reads it whole if it is a leaf, a struct without fields
    /// or empty, or pushes a frame.
    private void begin(int type, int count, SequenceListener listener) {
        RuntimeHooks.reach(RuntimeHooks.SAVE_WORK);
        listener.beginSequence(type, count);
        if (count == 0) {
            listener.endSequence();
            return;
        }
        var saved = schema.type(type);
        switch (saved) {
            case SavedType.Struct struct
            when struct.fields().isEmpty() -> {
                readZeroBytes(count, "a struct without fields");
                listener.endSequence();
            }
            case SavedType.Simple(var kind)
            when kind == SaveFormat.TYPE_UNIT -> {
                readZeroBytes(count, "a value of ()");
                listener.endSequence();
            }
            case SavedType.Struct _ -> push(type, count, false);
            case SavedType.Sum _, SavedType.Option _, SavedType.Result _ -> {
                var frame = push(type, count, true);
                readTags(frame, saved, listener);
            }
            default -> {
                readLeaves(saved, type, count, listener);
                listener.endSequence();
            }
        }
    }

    private Frame push(int type, int count, boolean variants) {
        var frame = frames[height];
        if (frame == null) {
            frame = new Frame();
            frames[height] = frame;
        }
        frame.type = type;
        frame.count = count;
        frame.variants = variants;
        frame.variant = -1;
        frame.next = 0;
        height++;
        return frame;
    }

    /// Reads `count` values of a struct without fields or of the unit type, `what`: one byte each, 0 (V12, R2-S1).
    private void readZeroBytes(int count, String what) {
        input.requireBytes(count, 1, "values", input.position());
        SaveWork.charge(count);
        for (var index = 0; index < count; index++) {
            var offset = input.position();
            var value = input.readByte();
            if (value != 0) {
                throw input.failure(offset, "the byte of " + what + " is " + value + ": it must be 0");
            }
        }
    }

    private void readTags(Frame frame, SavedType type, SequenceListener listener) {
        var variantCount = variantCount(type);
        input.requireBytes(frame.count, 1, "tags", input.position());
        SaveWork.charge(frame.count);
        frame.variantCount = variantCount;
        var counts = frame.variantCounts();
        Arrays.fill(counts, 0, variantCount, 0);
        var tags = new byte[frame.count];
        for (var index = 0; index < tags.length; index++) {
            var offset = input.position();
            var tag = input.readByte();
            if (tag >= variantCount) {
                throw input.failure(offset, "the tag " + tag + " is beyond the " + variantCount + " variants");
            }
            tags[index] = (byte) tag;
            counts[tag]++;
        }
        listener.tagColumn(tags);
    }

    private void readLeaves(SavedType type, int typeIndex, int count, SequenceListener listener) {
        // The loop that reads the leaves, each of at least a byte, and the listener's over them.
        SaveWork.charge(count);
        switch (type) {
            case SavedType.Simple(var kind) -> readSimpleLeaves(kind, typeIndex, count, listener);
            case SavedType.JavaClass javaClass ->
                listener.referenceColumn(readReferences(
                        count, typeIndex, javaClass.nullable() ? Reference.NULLABLE_JAVA : Reference.JAVA));
            case SavedType.Function _ -> listener.referenceColumn(readReferences(count, typeIndex, Reference.FUNCTION));
            default -> listener.referenceColumn(readReferences(count, typeIndex, Reference.COLLECTION));
        }
    }

    private void readSimpleLeaves(int kind, int typeIndex, int count, SequenceListener listener) {
        switch (kind) {
            case SaveFormat.TYPE_I32 -> listener.intColumn(readInts(count));
            case SaveFormat.TYPE_I64 -> listener.longColumn(readLongs(count));
            case SaveFormat.TYPE_F32 -> listener.floatColumn(readFloats(count));
            case SaveFormat.TYPE_BOOL -> listener.boolColumn(readBools(count));
            case SaveFormat.TYPE_SUBSCRIPTION ->
                listener.referenceColumn(readReferences(count, typeIndex, Reference.SUBSCRIPTION));
            case SaveFormat.TYPE_COROUTINE ->
                listener.referenceColumn(readReferences(count, typeIndex, Reference.COROUTINE));
            default -> listener.stringColumn(readStrings(count, kind == SaveFormat.TYPE_NULLABLE_STRING));
        }
    }

    private int[] readInts(int count) {
        input.requireBytes(count, Integer.BYTES, "i32 values", input.position());
        var values = new int[count];
        for (var index = 0; index < count; index++) {
            values[index] = input.readInt();
        }
        return values;
    }

    private long[] readLongs(int count) {
        input.requireBytes(count, Long.BYTES, "i64 values", input.position());
        var values = new long[count];
        for (var index = 0; index < count; index++) {
            values[index] = input.readLong();
        }
        return values;
    }

    private float[] readFloats(int count) {
        input.requireBytes(count, Float.BYTES, "f32 values", input.position());
        var values = new float[count];
        for (var index = 0; index < count; index++) {
            values[index] = Float.intBitsToFloat(input.readInt());
        }
        return values;
    }

    private boolean[] readBools(int count) {
        input.requireBytes(count, BOOL_WIDTH, "bool values", input.position());
        var values = new boolean[count];
        for (var index = 0; index < count; index++) {
            values[index] = input.readFlag("a bool");
        }
        return values;
    }

    private @Nullable String[] readStrings(int count, boolean nullable) {
        input.requireBytes(count, 1, "strings", input.position());
        var values = new @Nullable String[count];
        for (var index = 0; index < count; index++) {
            values[index] = nullable ? input.readNullableString() : input.readString("a string");
        }
        return values;
    }

    private int[] readReferences(int count, int type, Reference kind) {
        input.requireBytes(count, 1, "references", input.position());
        var references = new int[count];
        for (var index = 0; index < count; index++) {
            var offset = input.position();
            var value = input.readVarint();
            check(kind, value, type, offset);
            references[index] = (int) value;
        }
        return references;
    }

    private void check(Reference kind, long value, int type, int offset) {
        switch (kind) {
            case JAVA -> objects.checkJavaValue(value, false, offset);
            case NULLABLE_JAVA -> objects.checkJavaValue(value, true, offset);
            case COLLECTION -> objects.checkCollection(value, type, offset);
            case FUNCTION -> objects.checkFunctionValue(value, type, offset);
            case COROUTINE -> objects.checkCoroutine(value, offset);
            default -> objects.checkSubscription(value, offset);
        }
    }

    /// Returns the number of variants of a sum type, an `Option` or a `Result`.
    static int variantCount(SavedType type) {
        return type instanceof SavedType.Sum sum ? sum.variants().size() : 2;
    }

    /// Returns the fields of the variant `variant` of a sum type, or `null` for an `Option` or a `Result`, whose
    /// variants have one positional field or none.
    private static @Nullable List<SavedType.Field> variantFields(SavedType type, int variant) {
        return type instanceof SavedType.Sum sum ? sum.variants().get(variant).fields() : null;
    }

    /// Returns the number of fields of the variant `variant`: those of a sum type's variant, none for `None`,
    /// and one for `Some`, `Ok` and `Err`.
    private static int fieldCount(@Nullable List<SavedType.Field> fields, SavedType type, int variant) {
        if (fields != null) {
            return fields.size();
        }
        return type instanceof SavedType.Option && variant == NONE_TAG ? 0 : 1;
    }

    private static int fieldType(@Nullable List<SavedType.Field> fields, SavedType type, int variant, int field) {
        if (fields != null) {
            return fields.get(field).type();
        }
        return switch (type) {
            case SavedType.Option(var value) -> value;
            case SavedType.Result(var value, var error) -> variant == 0 ? value : error;
            default -> throw new IllegalStateException("no variants: " + type);
        };
    }

    /// The kinds of reference leaves.
    private enum Reference {
        JAVA,
        NULLABLE_JAVA,
        COLLECTION,
        FUNCTION,
        SUBSCRIPTION,
        COROUTINE
    }

    /// A struct or a set of variants being read.
    private static final class Frame {
        private int type;
        private int count;
        private boolean variants;
        private int variantCount;
        private int variant;
        private int next;
        private int @Nullable [] counts;

        /// Returns the counts of values per variant, allocated once for the most variants a type may have.
        int[] variantCounts() {
            var known = counts;
            if (known == null) {
                known = new int[Limits.MAX_VARIANTS];
                counts = known;
            }
            return known;
        }
    }
}
