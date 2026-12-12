package be.imgn.script.internal.save.evolution;

import be.imgn.script.internal.save.SaveWork;
import java.util.List;

/// The key columns of a saved map that hold each of its entries, in column order, with the entry's position in
/// each (milestone 7 design 5.13 "Bounded cost"): a column of a variant holds only the entries that select it, and
/// a key type may have many columns, so that finding an entry's scalars column by column would cost the map's
/// columns for each key text. Built once per map, on its first key text, in work linear in its key cells; then a
/// key text costs the scalars it shows.
final class KeyIndex {

    /// For each entry, where its columns start in [#columns] and [#positions]; one more for the end.
    private final int[] starts;

    private final int[] columns;
    private final int[] positions;

    private KeyIndex(int[] starts, int[] columns, int[] positions) {
        this.starts = starts;
        this.columns = columns;
        this.positions = positions;
    }

    /// Returns the index of the map of `entryCount` entries whose key columns are `keyColumns`.
    static KeyIndex of(List<SaveSkeleton.KeyColumn> keyColumns, int entryCount) {
        var starts = new int[entryCount + 1];
        var cells = 0;
        for (var column : keyColumns) {
            for (var entry : column.entries()) {
                starts[entry + 1]++;
            }
            cells += column.entries().length;
        }
        SaveWork.charge(2L * cells + keyColumns.size() + entryCount + 1);
        for (var entry = 0; entry < entryCount; entry++) {
            starts[entry + 1] += starts[entry];
        }
        var next = starts.clone();
        var columns = new int[cells];
        var positions = new int[cells];
        // Column by column, so that each entry's columns are in column order: the logical order of its scalars.
        for (var column = 0; column < keyColumns.size(); column++) {
            var entries = keyColumns.get(column).entries();
            for (var position = 0; position < entries.length; position++) {
                var at = next[entries[position]];
                columns[at] = column;
                positions[at] = position;
                next[entries[position]] = at + 1;
            }
        }
        return new KeyIndex(starts, columns, positions);
    }

    /// Returns the number of key columns that hold the entry `entry`.
    int columnCount(int entry) {
        return starts[entry + 1] - starts[entry];
    }

    /// Returns the `ordinal`-th key column that holds the entry `entry`.
    int column(int entry, int ordinal) {
        return columns[starts[entry] + ordinal];
    }

    /// Returns the position of the entry `entry` in its `ordinal`-th key column.
    int position(int entry, int ordinal) {
        return positions[starts[entry] + ordinal];
    }
}
