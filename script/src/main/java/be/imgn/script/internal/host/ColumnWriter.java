package be.imgn.script.internal.host;

import be.imgn.script.internal.layout.ColumnLayout;
import be.imgn.script.internal.runtime.support.Meter;
import be.imgn.script.internal.runtime.support.Storage;
import be.imgn.script.internal.save.StorageScalars;
import org.jspecify.annotations.Nullable;

/// Writes the elements of a new storage, before anything else holds it: the scalars of entry `i` go to entry
/// `i` of its columns, one per slot of the element's layout, each of the kind its scalar needs (milestone 5
/// design 4.1). A string it stores adds its bytes to the VM's size first (design VS1), as a script's store does:
/// the storage counts them from then on, and gives them back when it is freed.
final class ColumnWriter implements ScalarSink {

    private final Object[] columns;

    private final @Nullable Meter meter;

    /// Creates the writer of the columns of `storage`, which `layout` describes.
    ColumnWriter(Storage storage, ColumnLayout layout) {
        var described = layout.columns();
        columns = new Object[described.size()];
        meter = storage.shape().meter();
        for (var slot = 0; slot < columns.length; slot++) {
            columns[slot] = StorageScalars.columnOf(storage, described.get(slot));
        }
    }

    @Override
    public void setInt(int slot, int entry, int value) {
        switch (columns[slot]) {
            case byte[] tags -> tags[entry] = (byte) value;
            case int[] ints -> ints[entry] = value;
            case boolean[] bools -> bools[entry] = value != 0;
            default -> throw notOfKind(slot, "an int");
        }
    }

    @Override
    public void setBool(int slot, int entry, boolean value) {
        switch (columns[slot]) {
            case boolean[] bools -> bools[entry] = value;
            case int[] ints -> ints[entry] = value ? 1 : 0;
            default -> throw notOfKind(slot, "a bool");
        }
    }

    @Override
    public void setFloat(int slot, int entry, float value) {
        if (!(columns[slot] instanceof float[] floats)) {
            throw notOfKind(slot, "a float");
        }
        floats[entry] = value;
    }

    @Override
    public void setLong(int slot, int entry, long value) {
        if (!(columns[slot] instanceof long[] longs)) {
            throw notOfKind(slot, "a long");
        }
        longs[entry] = value;
    }

    @Override
    public void setReference(int slot, int entry, @Nullable Object value) {
        if (!(columns[slot] instanceof @Nullable Object[] references)) {
            throw notOfKind(slot, "a reference");
        }
        if (meter != null) {
            meter.grow(Meter.stringBytes(value));
        }
        references[entry] = value;
    }

    private static IllegalStateException notOfKind(int slot, String kind) {
        return new IllegalStateException("column " + slot + " does not hold " + kind);
    }
}
