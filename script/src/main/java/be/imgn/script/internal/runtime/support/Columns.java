package be.imgn.script.internal.runtime.support;

import java.util.Arrays;
import org.jspecify.annotations.Nullable;

/// The columns of a storage (milestone 5 design 4.1, 4.2): one array of columns per kind, the column of kind *k* and
/// number *n* at index *n* of its kind's array, every column at least as long as the storage's capacity: exactly as
/// long in a script's storage, and as long as the host made them in a host array's ([#wrap(ColumnShape, Object[])]).
/// The operations move
/// and clear whole entries, an entry being the same index in every column.
///
/// A storage replaces its columns only by allocating new ones and copying, so that growth allocates everything before
/// it changes anything (design 2.3, R8).
final class Columns {

    private final byte[][] tags;
    private final boolean[][] bools;
    private final int[][] ints;
    private final float[][] floats;
    private final long[][] longs;
    private final @Nullable Object[][] references;

    private Columns(
            byte[][] tags,
            boolean[][] bools,
            int[][] ints,
            float[][] floats,
            long[][] longs,
            @Nullable Object[][] references) {
        this.tags = tags;
        this.bools = bools;
        this.ints = ints;
        this.floats = floats;
        this.longs = longs;
        this.references = references;
    }

    /// Allocates the columns of `shape` with `capacity` entries, all neutral (`0`, `0.0f`, `0L`, `false`, `null`).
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
        var longs = new long[shape.longColumns()][];
        for (var column = 0; column < longs.length; column++) {
            longs[column] = new long[capacity];
        }
        var references = new Object[shape.referenceColumns()][];
        for (var column = 0; column < references.length; column++) {
            references[column] = new Object[capacity];
        }
        return new Columns(tags, bools, ints, floats, longs, references);
    }

    /// Returns columns made of `arrays`, a host array's arrays in layout order, each of the array class of its
    /// column's code in `shape` (design 6.2): the arrays themselves, not copies. A host array's shape has no tag or
    /// reference column.
    static Columns wrap(ColumnShape shape, Object[] arrays) {
        var bools = new boolean[shape.boolColumns()][];
        var ints = new int[shape.intColumns()][];
        var floats = new float[shape.floatColumns()][];
        var longs = new long[shape.longColumns()][];
        var boolCount = 0;
        var intCount = 0;
        var floatCount = 0;
        var longCount = 0;
        for (var position = 0; position < arrays.length; position++) {
            switch (shape.columnCode(position)) {
                case ColumnShape.BOOL_CODE -> bools[boolCount++] = (boolean[]) arrays[position];
                case ColumnShape.INT_CODE -> ints[intCount++] = (int[]) arrays[position];
                case ColumnShape.FLOAT_CODE -> floats[floatCount++] = (float[]) arrays[position];
                case ColumnShape.LONG_CODE -> longs[longCount++] = (long[]) arrays[position];
                default ->
                    throw new IllegalArgumentException("a host array has no column of the code "
                            .concat(String.valueOf(shape.columnCode(position))));
            }
        }
        return new Columns(new byte[0][], bools, ints, floats, longs, new Object[0][]);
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

    long[] longInteger(int column) {
        return longs[column];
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
        copyEach(longs, target.longs, count);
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
        shiftEach(longs, start + 1, start, moved);
        shiftEach(references, start + 1, start, moved);
        neutralise(end - 1);
    }

    /// Copies entry `from` of every column into entry `to` of `target`'s, which has the same shape: what a metered
    /// map's compaction into new columns does for each live entry.
    void copyEntryInto(Columns target, int from, int to) {
        for (var column = 0; column < tags.length; column++) {
            target.tags[column][to] = tags[column][from];
        }
        for (var column = 0; column < bools.length; column++) {
            target.bools[column][to] = bools[column][from];
        }
        for (var column = 0; column < ints.length; column++) {
            target.ints[column][to] = ints[column][from];
        }
        for (var column = 0; column < floats.length; column++) {
            target.floats[column][to] = floats[column][from];
        }
        for (var column = 0; column < longs.length; column++) {
            target.longs[column][to] = longs[column][from];
        }
        for (var column = 0; column < references.length; column++) {
            target.references[column][to] = references[column][from];
        }
    }

    /// Moves entry `from` into entry `to` of every column; entry `from` keeps its values. One entry is copied by
    /// an assignment per column of its own type: `System.arraycopy` of one entry of an array typed `Object` costs
    /// several times as much, which a map's compaction would pay for every entry it moves.
    void moveEntry(int from, int to) {
        for (var column : tags) {
            column[to] = column[from];
        }
        for (var column : bools) {
            column[to] = column[from];
        }
        for (var column : ints) {
            column[to] = column[from];
        }
        for (var column : floats) {
            column[to] = column[from];
        }
        for (var column : longs) {
            column[to] = column[from];
        }
        for (var column : references) {
            column[to] = column[from];
        }
    }

    /// Moves entry `from` into entry `to` of every column, then makes entry `from` neutral: [#moveEntry(int, int)]
    /// and [#neutralise(int)] in one pass over the columns, which is what a `swapRemove` of an entry other than the
    /// last does.
    void moveAndNeutralise(int from, int to) {
        for (var column : tags) {
            column[to] = column[from];
            column[from] = 0;
        }
        for (var column : bools) {
            column[to] = column[from];
            column[from] = false;
        }
        for (var column : ints) {
            column[to] = column[from];
            column[from] = 0;
        }
        for (var column : floats) {
            column[to] = column[from];
            column[from] = 0;
        }
        for (var column : longs) {
            column[to] = column[from];
            column[from] = 0;
        }
        for (var column : references) {
            column[to] = column[from];
            column[from] = null;
        }
    }

    /// Moves the entries from `first` to `length - 1` that `removed` does not mark down over the marked ones,
    /// keeping their order, column by column, and returns how many entries are kept: the compaction of
    /// `removeWhere` (milestone 6 design 4.2), `first` being the first marked entry. A primitive column copies each
    /// kept entry down, leaving stale values beyond the kept ones for the caller to neutralise; a reference column
    /// exchanges it with the removed one, so that the counted objects of the removed entries stay in the columns,
    /// counted, beyond the kept ones until they are released. One tight loop per column, rather than one pass that
    /// visits every column at each entry, keeps the compaction close to a hand-written one; each loop counts the
    /// kept entries on the way, and every shape has a column (a struct has a field, and no collection holds `()`).
    int compactUnmarked(boolean[] removed, int first, int length) {
        var kept = first;
        for (var column : tags) {
            kept = compactUnmarked(column, removed, first, length);
        }
        for (var column : bools) {
            kept = compactUnmarked(column, removed, first, length);
        }
        for (var column : ints) {
            kept = compactUnmarked(column, removed, first, length);
        }
        for (var column : floats) {
            kept = compactUnmarked(column, removed, first, length);
        }
        for (var column : longs) {
            kept = compactUnmarked(column, removed, first, length);
        }
        for (var column : references) {
            kept = exchangeUnmarked(column, removed, first, length);
        }
        return kept;
    }

    /// Copies the entries of `column` from `first` to `length - 1` that `removed` does not mark down over the
    /// marked ones, in order, and returns how many entries it keeps.
    private static int compactUnmarked(byte[] column, boolean[] removed, int first, int length) {
        var kept = first;
        for (var entry = first; entry < length; entry++) {
            if (!removed[entry]) {
                column[kept++] = column[entry];
            }
        }
        return kept;
    }

    private static int compactUnmarked(boolean[] column, boolean[] removed, int first, int length) {
        var kept = first;
        for (var entry = first; entry < length; entry++) {
            if (!removed[entry]) {
                column[kept++] = column[entry];
            }
        }
        return kept;
    }

    private static int compactUnmarked(int[] column, boolean[] removed, int first, int length) {
        var kept = first;
        for (var entry = first; entry < length; entry++) {
            if (!removed[entry]) {
                column[kept++] = column[entry];
            }
        }
        return kept;
    }

    private static int compactUnmarked(float[] column, boolean[] removed, int first, int length) {
        var kept = first;
        for (var entry = first; entry < length; entry++) {
            if (!removed[entry]) {
                column[kept++] = column[entry];
            }
        }
        return kept;
    }

    private static int compactUnmarked(long[] column, boolean[] removed, int first, int length) {
        var kept = first;
        for (var entry = first; entry < length; entry++) {
            if (!removed[entry]) {
                column[kept++] = column[entry];
            }
        }
        return kept;
    }

    /// Exchanges each entry of `column` from `first` to `length - 1` that `removed` does not mark with the first
    /// marked one before it, so that the kept entries end in order before the removed ones, and returns how many
    /// entries it keeps.
    private static int exchangeUnmarked(@Nullable Object[] column, boolean[] removed, int first, int length) {
        var kept = first;
        for (var entry = first; entry < length; entry++) {
            if (!removed[entry]) {
                var held = column[kept];
                column[kept++] = column[entry];
                column[entry] = held;
            }
        }
        return kept;
    }

    /// Permutes entries `0` to `length - 1` of every column in place (milestone 6 design 4.2): entry `i` receives
    /// what entry `order[i]` held. Each column follows the permutation's cycles, with one entry held aside per
    /// cycle; the entries of `order` are marked as visited by complementing them, and restored after each column.
    void permute(int[] order, int length) {
        for (var column : tags) {
            permuteTags(column, order, length);
        }
        for (var column : bools) {
            permuteBools(column, order, length);
        }
        for (var column : ints) {
            permuteInts(column, order, length);
        }
        for (var column : floats) {
            permuteFloats(column, order, length);
        }
        for (var column : longs) {
            permuteLongs(column, order, length);
        }
        for (var column : references) {
            permuteReferences(column, order, length);
        }
    }

    private static void permuteTags(byte[] column, int[] order, int length) {
        for (var start = 0; start < length; start++) {
            if (order[start] < 0) {
                continue;
            }
            var held = column[start];
            var current = start;
            var next = order[current];
            while (next != start) {
                column[current] = column[next];
                order[current] = ~next;
                current = next;
                next = order[current];
            }
            column[current] = held;
            order[current] = ~next;
        }
        restore(order, length);
    }

    private static void permuteBools(boolean[] column, int[] order, int length) {
        for (var start = 0; start < length; start++) {
            if (order[start] < 0) {
                continue;
            }
            var held = column[start];
            var current = start;
            var next = order[current];
            while (next != start) {
                column[current] = column[next];
                order[current] = ~next;
                current = next;
                next = order[current];
            }
            column[current] = held;
            order[current] = ~next;
        }
        restore(order, length);
    }

    private static void permuteInts(int[] column, int[] order, int length) {
        for (var start = 0; start < length; start++) {
            if (order[start] < 0) {
                continue;
            }
            var held = column[start];
            var current = start;
            var next = order[current];
            while (next != start) {
                column[current] = column[next];
                order[current] = ~next;
                current = next;
                next = order[current];
            }
            column[current] = held;
            order[current] = ~next;
        }
        restore(order, length);
    }

    private static void permuteFloats(float[] column, int[] order, int length) {
        for (var start = 0; start < length; start++) {
            if (order[start] < 0) {
                continue;
            }
            var held = column[start];
            var current = start;
            var next = order[current];
            while (next != start) {
                column[current] = column[next];
                order[current] = ~next;
                current = next;
                next = order[current];
            }
            column[current] = held;
            order[current] = ~next;
        }
        restore(order, length);
    }

    private static void permuteLongs(long[] column, int[] order, int length) {
        for (var start = 0; start < length; start++) {
            if (order[start] < 0) {
                continue;
            }
            var held = column[start];
            var current = start;
            var next = order[current];
            while (next != start) {
                column[current] = column[next];
                order[current] = ~next;
                current = next;
                next = order[current];
            }
            column[current] = held;
            order[current] = ~next;
        }
        restore(order, length);
    }

    private static void permuteReferences(@Nullable Object[] column, int[] order, int length) {
        for (var start = 0; start < length; start++) {
            if (order[start] < 0) {
                continue;
            }
            var held = column[start];
            var current = start;
            var next = order[current];
            while (next != start) {
                column[current] = column[next];
                order[current] = ~next;
                current = next;
                next = order[current];
            }
            column[current] = held;
            order[current] = ~next;
        }
        restore(order, length);
    }

    /// Restores the entries of `order` that a permutation of one column complemented to mark them visited.
    private static void restore(int[] order, int length) {
        for (var index = 0; index < length; index++) {
            order[index] = ~order[index];
        }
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
        for (var column : longs) {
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

    /// Copies entry 0 of every column into entries `1` to `end - 1`.
    void fillFromFirst(int end) {
        for (var column : tags) {
            Arrays.fill(column, 1, end, column[0]);
        }
        for (var column : bools) {
            Arrays.fill(column, 1, end, column[0]);
        }
        for (var column : ints) {
            Arrays.fill(column, 1, end, column[0]);
        }
        for (var column : floats) {
            Arrays.fill(column, 1, end, column[0]);
        }
        for (var column : longs) {
            Arrays.fill(column, 1, end, column[0]);
        }
        for (var column : references) {
            Arrays.fill(column, 1, end, column[0]);
        }
    }

    /// Makes entry `entry` of every column neutral, by an assignment per column rather than a fill of a range of
    /// one, as [#moveEntry(int, int)] copies one.
    void neutralise(int entry) {
        for (var column : tags) {
            column[entry] = 0;
        }
        for (var column : bools) {
            column[entry] = false;
        }
        for (var column : ints) {
            column[entry] = 0;
        }
        for (var column : floats) {
            column[entry] = 0;
        }
        for (var column : longs) {
            column[entry] = 0;
        }
        for (var column : references) {
            column[entry] = null;
        }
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
        for (var column : longs) {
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
