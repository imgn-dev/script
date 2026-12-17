package be.imgn.script.internal.save;

import be.imgn.script.internal.layout.ColumnLayout;
import be.imgn.script.internal.runtime.support.ColumnStorage;
import be.imgn.script.internal.runtime.support.MapStorage;
import be.imgn.script.internal.runtime.support.Storage;
import java.util.Arrays;
import org.jspecify.annotations.Nullable;

/// The scalars of the elements of an array or a list, or of the entries of a map, keys then values: its
/// columns, one per scalar of the element's layout in layout order, each of the kind its scalar needs and
/// numbered within it (milestone 5 design 4.1). A slot is a column's position in the layout, an entry an
/// element's or a map entry's position.
public final class StorageScalars implements ScalarSource {

    private static final int TAG_MASK = 0xFF;

    /// Each slot's column, the array of its kind; a reused instance may have more than its layout's.
    private Object[] columns;

    /// Creates the scalars of `storage`, whose columns `layout` describes.
    StorageScalars(Storage storage, ColumnLayout layout) {
        var described = layout.columns();
        this.columns = new Object[described.size()];
        for (var slot = 0; slot < described.size(); slot++) {
            columns[slot] = columnOf(storage, described.get(slot));
        }
    }

    /// Creates scalars that read no storage until [#readFrom(Storage, ColumnLayout)] points them at one: a walk of
    /// values that visits many storages reuses one per nesting level rather than allocating one per storage
    /// (milestone 9 design 3.3).
    public StorageScalars() {
        this.columns = new Object[0];
    }

    /// Makes these the scalars of `storage`, whose columns `layout` describes. Allocates only when `layout` has more
    /// columns than any storage these scalars read before.
    public void readFrom(Storage storage, ColumnLayout layout) {
        var described = layout.columns();
        if (described.size() > columns.length) {
            columns = new Object[described.size()];
        }
        for (var slot = 0; slot < described.size(); slot++) {
            columns[slot] = columnOf(storage, described.get(slot));
        }
    }

    /// Forgets the columns these scalars read, so that they keep no storage's contents reachable.
    public void clear() {
        Arrays.fill(columns, null);
    }

    /// Returns the column of `storage` that `column` describes: the array of its kind.
    public static Object columnOf(Storage storage, ColumnLayout.Column column) {
        return switch (storage) {
            case ColumnStorage list -> listColumn(list, column);
            case MapStorage map -> mapColumn(map, column);
        };
    }

    private static Object listColumn(ColumnStorage list, ColumnLayout.Column column) {
        var number = column.number();
        return switch (column.kind()) {
            case TAG -> list.tagColumn(number);
            case BOOL -> list.boolColumn(number);
            case INT -> list.intColumn(number);
            case FLOAT -> list.floatColumn(number);
            case LONG -> list.longColumn(number);
            case REFERENCE -> list.referenceColumn(number);
        };
    }

    private static Object mapColumn(MapStorage map, ColumnLayout.Column column) {
        var number = column.number();
        return switch (column.kind()) {
            case TAG -> map.tagColumn(number);
            case BOOL -> map.boolColumn(number);
            case INT -> map.intColumn(number);
            case FLOAT -> map.floatColumn(number);
            case LONG -> map.longColumn(number);
            case REFERENCE -> map.referenceColumn(number);
        };
    }

    @Override
    public int intAt(int slot, int entry) {
        return switch (columns[slot]) {
            case byte[] tags -> tags[entry] & TAG_MASK;
            case int[] ints -> ints[entry];
            case boolean[] bools -> bools[entry] ? 1 : 0;
            default -> throw notOfKind(slot, "an int");
        };
    }

    @Override
    public boolean boolAt(int slot, int entry) {
        return switch (columns[slot]) {
            case boolean[] bools -> bools[entry];
            case int[] ints -> ints[entry] != 0;
            default -> throw notOfKind(slot, "a bool");
        };
    }

    @Override
    public float floatAt(int slot, int entry) {
        if (columns[slot] instanceof float[] floats) {
            return floats[entry];
        }
        throw notOfKind(slot, "a float");
    }

    @Override
    public long longAt(int slot, int entry) {
        if (columns[slot] instanceof long[] longs) {
            return longs[entry];
        }
        throw notOfKind(slot, "a long");
    }

    @Override
    public @Nullable Object referenceAt(int slot, int entry) {
        if (columns[slot] instanceof Object[] references) {
            return references[entry];
        }
        throw notOfKind(slot, "a reference");
    }

    private IllegalStateException notOfKind(int slot, String kind) {
        return new IllegalStateException("cannot save: column " + slot + " does not hold " + kind);
    }
}
