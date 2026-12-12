package be.imgn.script.internal.save.evolution;

import be.imgn.script.internal.layout.ColumnLayout;
import be.imgn.script.internal.layout.Layout;
import be.imgn.script.internal.runtime.support.ColumnStorage;
import be.imgn.script.internal.runtime.support.MapStorage;
import be.imgn.script.internal.runtime.support.Storage;
import java.lang.constant.ConstantDescs;
import org.jspecify.annotations.Nullable;

/// Where the building of a save's state writes the scalars of converted values (milestone 7 design 9.1): the
/// columns of a storage, one per scalar of its element's layout, or the boxed scalars of one value. Each scalar
/// is addressed by its entry and its **slot**, its position in the layout of the target's values; an `int`
/// written to a tag column is narrowed, to a `bool` column or scalar compared with 0.
abstract sealed class ScalarTarget {

    private static final int TAG_MASK = 0xFF;

    /// Writes the `int`, tag or `bool` `value` at `slot` of entry `entry`.
    abstract void writeInt(int entry, int slot, int value);

    /// Writes the `f32` `value` at `slot` of entry `entry`.
    abstract void writeFloat(int entry, int slot, float value);

    /// Writes the reference `value` at `slot` of entry `entry`.
    abstract void writeReference(int entry, int slot, @Nullable Object value);

    /// Returns the `int` at `slot` of entry `entry`: a tag unsigned, a `bool` as 0 or 1.
    abstract int readInt(int entry, int slot);

    /// Writes a boxed scalar: an `Integer`, a `Boolean`, a `Float`, or a reference.
    final void writeBoxed(int entry, int slot, @Nullable Object value) {
        switch (value) {
            case Integer integer -> writeInt(entry, slot, integer);
            case Boolean bool -> writeInt(entry, slot, bool ? 1 : 0);
            case Float real -> writeFloat(entry, slot, real);
            case null, default -> writeReference(entry, slot, value);
        }
    }

    /// Returns the target of the columns of `storage`, laid out as `layout` says.
    static ScalarTarget of(Storage storage, ColumnLayout layout) {
        var columns = layout.columns();
        var arrays = new Object[columns.size()];
        for (var slot = 0; slot < arrays.length; slot++) {
            arrays[slot] = columnOf(storage, columns.get(slot));
        }
        return new Columns(arrays);
    }

    private static Object columnOf(Storage storage, ColumnLayout.Column column) {
        var number = column.number();
        if (storage instanceof MapStorage map) {
            return switch (column.kind()) {
                case TAG -> map.tagColumn(number);
                case BOOL -> map.boolColumn(number);
                case INT -> map.intColumn(number);
                case FLOAT -> map.floatColumn(number);
                case REFERENCE -> map.referenceColumn(number);
            };
        }
        var list = (ColumnStorage) storage;
        return switch (column.kind()) {
            case TAG -> list.tagColumn(number);
            case BOOL -> list.boolColumn(number);
            case INT -> list.intColumn(number);
            case FLOAT -> list.floatColumn(number);
            case REFERENCE -> list.referenceColumn(number);
        };
    }

    /// Returns the target of one value of layout `layout`, its scalars boxed: a `Boolean` for a `bool`, an
    /// `Integer` for any other `int` scalar, a `Float`, or a reference.
    static Box box(Layout layout) {
        var scalars = layout.scalars();
        var bools = new boolean[scalars.size()];
        var neutral = new Object[scalars.size()];
        for (var slot = 0; slot < bools.length; slot++) {
            bools[slot] = scalars.get(slot).jvmClass().equals(ConstantDescs.CD_boolean);
            neutral[slot] =
                    bools[slot] ? false : Fillers.neutral(scalars.get(slot).kind());
        }
        return new Box(bools, neutral);
    }

    /// The columns of a storage.
    static final class Columns extends ScalarTarget {

        private final Object[] arrays;

        Columns(Object[] arrays) {
            this.arrays = arrays;
        }

        @Override
        void writeInt(int entry, int slot, int value) {
            switch (arrays[slot]) {
                case byte[] tags -> tags[entry] = (byte) value;
                case boolean[] bools -> bools[entry] = value != 0;
                case int[] ints -> ints[entry] = value;
                default -> throw new IllegalStateException("no int column at " + slot);
            }
        }

        @Override
        void writeFloat(int entry, int slot, float value) {
            ((float[]) arrays[slot])[entry] = value;
        }

        @Override
        void writeReference(int entry, int slot, @Nullable Object value) {
            ((Object[]) arrays[slot])[entry] = value;
        }

        @Override
        int readInt(int entry, int slot) {
            return switch (arrays[slot]) {
                case byte[] tags -> tags[entry] & TAG_MASK;
                case boolean[] bools -> bools[entry] ? 1 : 0;
                case int[] ints -> ints[entry];
                default -> throw new IllegalStateException("no int column at " + slot);
            };
        }

        /// Returns the column at `slot`.
        Object column(int slot) {
            return arrays[slot];
        }
    }

    /// The boxed scalars of one value.
    static final class Box extends ScalarTarget {

        private final boolean[] bools;
        private final @Nullable Object[] scalars;

        Box(boolean[] bools, @Nullable Object[] neutral) {
            this.bools = bools;
            this.scalars = neutral;
        }

        @Override
        void writeInt(int entry, int slot, int value) {
            scalars[slot] = bools[slot] ? Boolean.valueOf(value != 0) : Integer.valueOf(value);
        }

        @Override
        void writeFloat(int entry, int slot, float value) {
            scalars[slot] = value;
        }

        @Override
        void writeReference(int entry, int slot, @Nullable Object value) {
            scalars[slot] = value;
        }

        @Override
        int readInt(int entry, int slot) {
            return switch (scalars[slot]) {
                case Boolean bool -> bool ? 1 : 0;
                case Integer integer -> integer;
                case null, default -> 0;
            };
        }

        /// Returns the scalars, in layout order.
        @Nullable
        Object[] scalars() {
            return scalars.clone();
        }
    }
}
