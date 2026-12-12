package be.imgn.script.internal.save.evolution;

import be.imgn.script.internal.layout.Limits;
import be.imgn.script.internal.save.SavedSchema;
import be.imgn.script.internal.save.SavedType;
import be.imgn.script.internal.save.SequenceListener;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// Follows the nesting of the sequences a decoder reports (milestone 7 design 4.3, FMT4) with an explicit stack of
/// frames, one per open sequence: which saved type it is of, which values of its holder it holds (their
/// **entries**: an element's or a map entry's position, 0 for a single value), how a path names them from the
/// holder, which field of its parent it is, and, for a sum type, its tags and the variant being read. Subclasses
/// receive each sequence as it begins and each column with its frame, and keep their own state per frame.
///
/// A sequence begun with no open frame is a **top** sequence: its holder sets its entries and its first path
/// step with [#nextTop(int[], PathStep)] before the decoder begins it.
///
/// @param <S> what a subclass keeps per frame
abstract class SequenceFrames<S> implements SequenceListener {

    private static final int DEPTH = Limits.MAX_NESTING + 2;

    private static final int TAG_MASK = 0xFF;

    private final List<Frame<S>> stack = new ArrayList<>();
    private int height;
    private SavedSchema schema = new SavedSchema(List.of(), List.of(), List.of(), List.of(), List.of());
    private int[] topEntries = new int[0];
    private @Nullable PathStep topStep;

    SequenceFrames() {
        for (var index = 0; index < DEPTH; index++) {
            stack.add(new Frame<>());
        }
    }

    /// Sets the schema the types of the sequences refer to.
    final void useSchema(SavedSchema savedSchema) {
        this.schema = savedSchema;
    }

    final SavedSchema savedSchema() {
        return schema;
    }

    /// Sets the entries and the first path step of the next top sequence.
    final void nextTop(int[] entries, @Nullable PathStep step) {
        topEntries = entries;
        topStep = step;
    }

    /// Returns the entries `0` to `count - 1`.
    static int[] consecutive(int count) {
        var entries = new int[count];
        for (var index = 0; index < count; index++) {
            entries[index] = index;
        }
        return entries;
    }

    @Override
    public final void beginSequence(int type, int count) {
        var frame = stack.get(height);
        frame.type = type;
        frame.nextField = 0;
        frame.tags = null;
        frame.variant = -1;
        frame.variantEntries = new int[0];
        if (height == 0) {
            frame.entries = topEntries.length == count ? topEntries : consecutive(count);
            frame.step = topStep;
            frame.field = -1;
            height++;
            frame.state = enterTop(frame);
        } else {
            var parent = stack.get(height - 1);
            placeInParent(parent, frame);
            height++;
            frame.state = enterField(parent, frame.field, frame);
        }
    }

    private void placeInParent(Frame<S> parent, Frame<S> frame) {
        var field = parent.nextField;
        parent.nextField++;
        frame.field = field;
        if (parent.tags == null) {
            frame.entries = parent.entries;
            var fields = ((SavedType.Struct) schema.type(parent.type)).fields();
            frame.step = new PathStep(parent.step, fieldName(fields.get(field), field));
        } else {
            frame.entries = parent.variantEntries;
            var variantName = SavedTypes.variantName(schema.type(parent.type), parent.variant);
            var fieldName = SavedTypes.variantFieldName(schema.type(parent.type), parent.variant, field);
            frame.step = new PathStep(parent.step, variantName + "." + fieldName);
        }
    }

    private static String fieldName(SavedType.Field field, int position) {
        var name = field.name();
        return name == null ? Integer.toString(position) : name;
    }

    @Override
    public final void tagColumn(byte[] tags) {
        var frame = top();
        frame.tags = tags;
        onTags(frame, tags);
    }

    @Override
    public final void beginVariant(int variant, int selectedCount) {
        var frame = top();
        var tags = frame.tags;
        var selection = new int[selectedCount];
        var next = 0;
        for (var index = 0; tags != null && index < tags.length; index++) {
            if ((tags[index] & TAG_MASK) == variant) {
                selection[next] = frame.entries[index];
                next++;
            }
        }
        frame.variant = variant;
        frame.nextField = 0;
        frame.variantEntries = selection;
        onVariant(frame, variant);
    }

    @Override
    public final void intColumn(int[] values) {
        onInts(top(), values);
    }

    @Override
    public final void floatColumn(float[] values) {
        onFloats(top(), values);
    }

    @Override
    public final void boolColumn(boolean[] values) {
        onBools(top(), values);
    }

    @Override
    public final void stringColumn(@Nullable String[] values) {
        onStrings(top(), values);
    }

    @Override
    public final void referenceColumn(int[] references) {
        onReferences(top(), references);
    }

    @Override
    public final void endSequence() {
        var frame = top();
        onEnd(frame);
        frame.state = null;
        height--;
        if (height == 0) {
            topEntries = new int[0];
            topStep = null;
        }
    }

    private Frame<S> top() {
        return stack.get(height - 1);
    }

    /// Returns the state of the top sequence `frame`.
    abstract @Nullable S enterTop(Frame<S> frame);

    /// Returns the state of `frame`, the sequence of field `field` of `parent`'s struct, or of its variant being
    /// read.
    abstract @Nullable S enterField(Frame<S> parent, int field, Frame<S> frame);

    void onTags(Frame<S> frame, byte[] tags) {}

    void onVariant(Frame<S> frame, int variant) {}

    void onInts(Frame<S> frame, int[] values) {}

    void onFloats(Frame<S> frame, float[] values) {}

    void onBools(Frame<S> frame, boolean[] values) {}

    void onStrings(Frame<S> frame, @Nullable String[] values) {}

    void onReferences(Frame<S> frame, int[] references) {}

    void onEnd(Frame<S> frame) {}

    /// An open sequence.
    ///
    /// @param <S> what the subclass keeps per frame
    static final class Frame<S> {

        /// The saved type of its values.
        private int type;

        /// Its position among its parent's fields, or among the fields of its parent's variant; -1 for a top one.
        private int field;

        /// The entries of its values in their holder, one per value.
        private int[] entries = new int[0];

        /// How a path names its values from their holder: the fields and variants from the top sequence.
        private @Nullable PathStep step;

        /// The next field to begin.
        private int nextField;

        /// The tags of a sum-typed sequence's values, once read.
        private byte @Nullable [] tags;

        /// The variant being read, -1 before the first.
        private int variant;

        /// The entries of the values that select [#variant].
        private int[] variantEntries = new int[0];

        /// The subclass's state.
        private @Nullable S state;

        int type() {
            return type;
        }

        int field() {
            return field;
        }

        int[] entries() {
            return entries;
        }

        @Nullable
        PathStep step() {
            return step;
        }

        int variant() {
            return variant;
        }

        @Nullable
        S state() {
            return state;
        }
    }
}
