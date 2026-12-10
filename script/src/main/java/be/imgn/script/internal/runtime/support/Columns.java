package be.imgn.script.internal.runtime.support;

import java.util.Arrays;
import org.jspecify.annotations.Nullable;

/// The columns of a storage (milestone 5 design 4.1, 4.2): one array of columns per kind, the column of kind *k* and
/// number *n* at index *n* of its kind's array, every column as long as the storage's capacity. The operations move
/// and clear whole entries, an entry being the same index in every column.
///
/// A storage replaces its columns only by allocating new ones and copying, so that growth allocates everything before
/// it changes anything (design 2.3, R8).
final class Columns {

    private final byte[][] tags;
    private final boolean[][] bools;
    private final int[][] ints;
    private final float[][] floats;
    private final @Nullable Object[][] references;

    private Columns(byte[][] tags, boolean[][] bools, int[][] ints, float[][] floats, @Nullable Object[][] references) {
        this.tags = tags;
        this.bools = bools;
        this.ints = ints;
        this.floats = floats;
        this.references = references;
    }

    /// Allocates the columns of `shape` with `capacity` entries, all neutral (`0`, `0.0f`, `false`, `null`).
    static Columns allocate(ColumnShape shape, int capacity) {
        RuntimeHooks.reach(RuntimeHooks.ALLOCATION);
        var tags = new byte[shape.tagColumns()][];
        for (var column = 0; column < tags.length; column++) {
            tags[column] = new byte[capacity];
        }
        var bools = new boolean[shape.boolColumns()][];
        for (var column = 0; column < bools.length; column++) {
            bools[column] = new boolean[capacity];
        }
        var ints = new int[shape.intColumns()][];
        for (var column = 0; column < ints.length; column++) {
            ints[column] = new int[capacity];
        }
        var floats = new float[shape.floatColumns()][];
        for (var column = 0; column < floats.length; column++) {
            floats[column] = new float[capacity];
        }
        var references = new Object[shape.referenceColumns()][];
        for (var column = 0; column < references.length; column++) {
            references[column] = new Object[capacity];
        }
        return new Columns(tags, bools, ints, floats, references);
    }

    byte[] tag(int column) {
        return tags[column];
    }

    boolean[] bool(int column) {
        return bools[column];
    }

    int[] integer(int column) {
        return ints[column];
    }

    float[] floating(int column) {
        return floats[column];
    }

    @Nullable
    Object[] reference(int column) {
        return references[column];
    }

    /// Copies entries `0` to `count - 1` of every column into the same entries of `target`'s, which has the same
    /// shape.
    void copyInto(Columns target, int count) {
        copyEach(tags, target.tags, count);
        copyEach(bools, target.bools, count);
        copyEach(ints, target.ints, count);
        copyEach(floats, target.floats, count);
        copyEach(references, target.references, count);
    }

    /// Copies the first `count` entries of each column of `sources` into the column of the same number of
    /// `targets`: `System.arraycopy` takes any array, so one method serves every kind.
    private static void copyEach(Object[] sources, Object[] targets, int count) {
        for (var column = 0; column < sources.length; column++) {
            System.arraycopy(sources[column], 0, targets[column], 0, count);
        }
    }

    /// Moves entries `start + 1` to `end - 1` down by one, over entry `start`, then makes entry `end - 1` neutral.
    void closeGap(int start, int end) {
        var moved = end - start - 1;
        shiftEach(tags, start + 1, start, moved);
        shiftEach(bools, start + 1, start, moved);
        shiftEach(ints, start + 1, start, moved);
        shiftEach(floats, start + 1, start, moved);
        shiftEach(references, start + 1, start, moved);
        neutralise(end - 1);
    }

    /// Moves entry `from` into entry `to` of every column; entry `from` keeps its values.
    void moveEntry(int from, int to) {
        shiftEach(tags, from, to, 1);
        shiftEach(bools, from, to, 1);
        shiftEach(ints, from, to, 1);
        shiftEach(floats, from, to, 1);
        shiftEach(references, from, to, 1);
    }

    private static void shiftEach(Object[] columns, int from, int to, int count) {
        for (var column : columns) {
            System.arraycopy(column, from, column, to, count);
        }
    }

    /// Moves the entry at `end` to `index`, and entries `index` to `end - 1` up by one: the new element a list
    /// insertion wrote beyond its length takes its place.
    void insertLastAt(int index, int end) {
        var moved = end - index;
        for (var column : tags) {
            var inserted = column[end];
            System.arraycopy(column, index, column, index + 1, moved);
            column[index] = inserted;
        }
        for (var column : bools) {
            var inserted = column[end];
            System.arraycopy(column, index, column, index + 1, moved);
            column[index] = inserted;
        }
        for (var column : ints) {
            var inserted = column[end];
            System.arraycopy(column, index, column, index + 1, moved);
            column[index] = inserted;
        }
        for (var column : floats) {
            var inserted = column[end];
            System.arraycopy(column, index, column, index + 1, moved);
            column[index] = inserted;
        }
        for (var column : references) {
            var inserted = column[end];
            System.arraycopy(column, index, column, index + 1, moved);
            column[index] = inserted;
        }
    }

    /// Makes entry `entry` of every column neutral.
    void neutralise(int entry) {
        neutraliseRange(entry, entry + 1);
    }

    /// Makes entries `start` to `end - 1` of every column neutral.
    void neutraliseRange(int start, int end) {
        for (var column : tags) {
            Arrays.fill(column, start, end, (byte) 0);
        }
        for (var column : bools) {
            Arrays.fill(column, start, end, false);
        }
        for (var column : ints) {
            Arrays.fill(column, start, end, 0);
        }
        for (var column : floats) {
            Arrays.fill(column, start, end, 0);
        }
        neutraliseReferences(start, end);
    }

    /// Makes entries `start` to `end - 1` of every reference column `null`.
    void neutraliseReferences(int start, int end) {
        for (var column : references) {
            Arrays.fill(column, start, end, null);
        }
    }
}
