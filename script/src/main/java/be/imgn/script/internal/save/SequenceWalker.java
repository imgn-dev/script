package be.imgn.script.internal.save;

import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.runtime.support.RuntimeHooks;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.BuiltinVariants;
import be.imgn.script.internal.semantics.FieldSymbol;
import be.imgn.script.internal.semantics.OptionType;
import be.imgn.script.internal.semantics.ResultType;
import be.imgn.script.internal.semantics.StructType;
import be.imgn.script.internal.semantics.SumType;
import be.imgn.script.internal.semantics.Type;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// Walks a sequence of values in the order of the save format (milestone 7 design 4.3, FMT4), with an explicit
/// work list (FMT5): a struct as the sequences of its fields in field order, a sum type, an `Option` or a
/// `Result` as its tag column and then, for each variant that at least one value selects, in variant order, the
/// sequence of the values that select it as a struct of the variant's fields; a leaf type as one column. A
/// variant no value selects is never entered, so the work follows the values, never the number of leaves of the
/// type.
///
/// The walk is logical: it finds each field's scalars through the type's layout (milestone 4 design 7.1), by
/// field and variant, never by a physical slot alone.
final class SequenceWalker {

    private final Layouts layouts;

    SequenceWalker(Layouts layouts) {
        this.layouts = layouts;
    }

    /// Walks the sequence of `fields`, one value per entry of `entries`, as the fields of a struct, their
    /// scalars in `source`; reports to `sink` in file order. `holder` names each entry's value.
    void walk(List<Field> fields, ScalarSource source, int[] entries, SequencePath holder, SequenceSink sink) {
        var pending = new ArrayDeque<Frame>();
        for (var index = fields.size() - 1; index >= 0; index--) {
            var field = fields.get(index);
            var step = field.name() == null ? null : new LeafPath.Step(null, field.name());
            pending.push(new Frame(field.type(), field.slots(), entries, step));
        }
        while (!pending.isEmpty()) {
            var frame = pending.pop();
            RuntimeHooks.reach(RuntimeHooks.SAVE_WORK);
            switch (frame.type()) {
                case StructType struct -> pushStructFields(struct, frame, pending, sink);
                case SumType _, OptionType _, ResultType _ -> pushVariants(frame, source, pending, sink);
                case BuiltinType.UNIT -> {
                    SaveWork.charge(frame.entries().length);
                    sink.fieldlessStruct(frame.entries().length);
                }
                default -> {
                    // A sink's loop over the entries of a leaf.
                    SaveWork.charge(frame.entries().length);
                    sink.leaf(frame.type(), source, frame.slots()[0], frame.entries(), pathOf(holder, frame));
                }
            }
        }
    }

    private static LeafPath pathOf(SequencePath holder, Frame frame) {
        return new LeafPath(holder, frame.step());
    }

    /// Pushes the fields of `frame`'s struct, the first on top; reports a struct without fields.
    private void pushStructFields(StructType struct, Frame frame, Deque<Frame> pending, SequenceSink sink) {
        var fields = struct.symbol().fields();
        if (fields.isEmpty()) {
            SaveWork.charge(frame.entries().length);
            sink.fieldlessStruct(frame.entries().length);
            return;
        }
        var offsets = new int[fields.size()];
        var offset = 0;
        for (var index = 0; index < fields.size(); index++) {
            offsets[index] = offset;
            offset += layouts.layoutOf(fields.get(index).type()).scalarCount();
        }
        for (var index = fields.size() - 1; index >= 0; index--) {
            var field = fields.get(index);
            var count = layouts.layoutOf(field.type()).scalarCount();
            var slots = new int[count];
            System.arraycopy(frame.slots(), offsets[index], slots, 0, count);
            var step = new LeafPath.Step(frame.step(), field.name());
            pending.push(new Frame(field.type(), slots, frame.entries(), step));
        }
    }

    /// Reports the tag column of `frame`, then pushes, for each variant some value selects, the fields of the
    /// values that select it, the first variant's first field on top.
    private void pushVariants(Frame frame, ScalarSource source, Deque<Frame> pending, SequenceSink sink) {
        var type = frame.type();
        var entries = frame.entries();
        var variantCount = BuiltinVariants.variantCount(type);
        SaveWork.charge(2L * entries.length + variantCount);
        var tags = new int[entries.length];
        var selected = new int[variantCount];
        for (var index = 0; index < entries.length; index++) {
            var tag = source.intAt(frame.slots()[0], entries[index]);
            if (tag >= variantCount) {
                throw new IllegalStateException("cannot save: a value of " + type.displayName() + " has the tag " + tag
                        + ", which is no variant");
            }
            tags[index] = tag;
            selected[tag]++;
        }
        sink.tags(tags);
        // The entries by variant, in entry order within each, in one pass rather than one per variant.
        var starts = new int[variantCount + 1];
        for (var tag = 0; tag < variantCount; tag++) {
            starts[tag + 1] = starts[tag] + selected[tag];
        }
        var byVariant = new int[entries.length];
        var cursors = Arrays.copyOf(starts, variantCount);
        for (var index = 0; index < entries.length; index++) {
            byVariant[cursors[tags[index]]++] = entries[index];
        }
        for (var tag = variantCount - 1; tag >= 0; tag--) {
            if (selected[tag] > 0) {
                pushVariant(frame, tag, Arrays.copyOfRange(byVariant, starts[tag], starts[tag + 1]), pending);
            }
        }
    }

    /// Pushes the fields of the variant `tag` of `frame`'s type, for the values of `selection`, the first on
    /// top.
    private void pushVariant(Frame frame, int tag, int[] selection, Deque<Frame> pending) {
        var type = frame.type();
        List<FieldSymbol> fields = BuiltinVariants.fieldsOf(type, tag);
        var variantName = BuiltinVariants.nameOf(type, tag);
        for (var index = fields.size() - 1; index >= 0; index--) {
            var field = fields.get(index);
            var fieldSlots = layouts.fieldSlots(type, tag, index);
            var slots = new int[fieldSlots.size()];
            for (var position = 0; position < slots.length; position++) {
                slots[position] = frame.slots()[fieldSlots.get(position)];
            }
            var step = new LeafPath.Step(frame.step(), variantName + "." + field.name());
            pending.push(new Frame(field.type(), slots, selection, step));
        }
    }

    /// A field of the value a sequence walks: its name in paths, `null` for the value itself; its type; and the
    /// slots of its scalars in the source, in its layout's order.
    static final class Field {

        private final @Nullable String name;
        private final Type type;
        private final int[] slots;

        Field(@Nullable String name, Type type, int[] slots) {
            this.name = name;
            this.type = type;
            this.slots = slots;
        }

        @Nullable
        String name() {
            return name;
        }

        Type type() {
            return type;
        }

        int[] slots() {
            return slots;
        }

        /// Returns the field of a whole value of `type` whose scalars are the first slots of the source.
        static Field whole(Type type, int scalarCount) {
            return new Field(null, type, consecutiveSlots(0, scalarCount));
        }

        /// Returns the slots `from` to `from + count - 1`.
        static int[] consecutiveSlots(int from, int count) {
            var slots = new int[count];
            for (var index = 0; index < count; index++) {
                slots[index] = from + index;
            }
            return slots;
        }
    }

    /// A pending sequence: of type `type`, its scalars at `slots`, for the values of `entries`, named by `step`.
    private static final class Frame {

        private final Type type;
        private final int[] slots;
        private final int[] entries;
        private final LeafPath.@Nullable Step step;

        Frame(Type type, int[] slots, int[] entries, LeafPath.@Nullable Step step) {
            this.type = type;
            this.slots = slots;
            this.entries = entries;
            this.step = step;
        }

        Type type() {
            return type;
        }

        int[] slots() {
            return slots;
        }

        int[] entries() {
            return entries;
        }

        LeafPath.@Nullable Step step() {
            return step;
        }
    }
}
