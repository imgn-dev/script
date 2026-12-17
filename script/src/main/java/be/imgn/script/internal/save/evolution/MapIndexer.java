package be.imgn.script.internal.save.evolution;

import be.imgn.script.internal.layout.ColumnLayout;
import be.imgn.script.internal.runtime.support.Floats;
import be.imgn.script.internal.runtime.support.KeyEquality;
import be.imgn.script.internal.runtime.support.MapStorage;
import be.imgn.script.internal.runtime.support.ProbeBudget;
import be.imgn.script.internal.runtime.support.RuntimeHooks;
import be.imgn.script.internal.runtime.support.Strings;
import org.jspecify.annotations.Nullable;

/// Indexes the converted keys of a map being built (milestone 7 design X7, plan refinement 5): hashes each key's
/// columns with the formula generated code uses (`h = 31 * h + s` over the key's scalars in layout order), and
/// builds the index with [MapStorage]'s budgeted builder, entry by entry, so that an entry whose converted key
/// equals an earlier one's can be left out, the later entries moving down.
final class MapIndexer implements KeyEquality {

    private static final int HASH_FACTOR = 31;
    private static final int TAG_MASK = 0xFF;

    /// What the indexing found.
    enum Outcome {
        /// Every entry has its slot.
        INDEXED,
        /// An entry's key equals an earlier one's.
        REPEATED,
        /// The budget ran out.
        EXHAUSTED
    }

    private final MapStorage map;
    private final Object[] keyColumns;
    private final Object[] allColumns;
    private final int[] hashes;
    private final int[] index;
    private final ProbeBudget budget;
    private int count;

    /// The entry being indexed, the next one taken in, and the number kept.
    private int next;

    private int kept;

    /// Creates the indexer of the `count` entries of `map`, whose columns `target` writes and `layout` lays out.
    MapIndexer(MapStorage map, ScalarTarget.Columns target, ColumnLayout layout, int count, ProbeBudget budget) {
        this.map = map;
        this.count = count;
        this.budget = budget;
        var columns = layout.columns().size();
        allColumns = new Object[columns];
        for (var slot = 0; slot < columns; slot++) {
            allColumns[slot] = target.column(slot);
        }
        keyColumns = new Object[layout.keyColumns()];
        System.arraycopy(allColumns, 0, keyColumns, 0, keyColumns.length);
        hashes = map.hashColumn();
        index = MapStorage.loadingIndex(map.capacity());
    }

    /// Indexes the entries from where it stopped, and returns what it found: on [Outcome#REPEATED], [#repeated()]
    /// is the entry whose key repeats, which [#drop()] leaves out or the caller gives up on.
    Outcome indexNext() {
        while (next < count) {
            if (next != kept) {
                move(next, kept);
            }
            hashes[kept] = hash(kept);
            var outcome = MapStorage.indexLoadedKeys(index, hashes, kept, kept + 1, this, budget);
            if (outcome == MapStorage.BUDGET_EXHAUSTED) {
                return Outcome.EXHAUSTED;
            }
            if (outcome != MapStorage.KEYS_INDEXED) {
                return Outcome.REPEATED;
            }
            next++;
            kept++;
        }
        return Outcome.INDEXED;
    }

    /// Returns the position, among the entries kept so far, of the entry whose key repeats.
    int repeated() {
        return kept;
    }

    /// Leaves out the entry whose key repeats.
    void drop() {
        next++;
    }

    /// Publishes the entries kept, once [#indexNext()] returned [Outcome#INDEXED].
    void publish() {
        count = kept;
        map.publishLoadedEntries(index, kept);
        map.neutraliseBeyondLength();
    }

    private void move(int from, int to) {
        for (var column : allColumns) {
            System.arraycopy(column, from, column, to, 1);
        }
    }

    private int hash(int entry) {
        RuntimeHooks.reach(RuntimeHooks.SAVE_WORK);
        var hash = 0;
        for (var column : keyColumns) {
            hash = HASH_FACTOR * hash + scalarHash(column, entry);
        }
        return hash;
    }

    private static int scalarHash(Object column, int entry) {
        return switch (column) {
            case byte[] tags -> tags[entry] & TAG_MASK;
            case boolean[] bools -> bools[entry] ? 1 : 0;
            case int[] ints -> ints[entry];
            case long[] longs -> Long.hashCode(longs[entry]);
            case float[] floats -> Floats.keyBits(floats[entry]);
            case Object[] references -> Strings.hashNullable((@Nullable String) references[entry]);
            default -> throw new IllegalStateException("not a column: " + column);
        };
    }

    @Override
    public boolean equalKeys(int first, int second, ProbeBudget probeBudget) {
        for (var column : keyColumns) {
            if (!probeBudget.charge(1) || !equalScalars(column, first, second, probeBudget)) {
                return false;
            }
        }
        return true;
    }

    private static boolean equalScalars(Object column, int first, int second, ProbeBudget budget) {
        return switch (column) {
            case byte[] tags -> (tags[first] & TAG_MASK) == (tags[second] & TAG_MASK);
            case boolean[] bools -> bools[first] == bools[second];
            case int[] ints -> ints[first] == ints[second];
            case long[] longs -> longs[first] == longs[second];
            case float[] floats -> Floats.identical(floats[first], floats[second]);
            case Object[] references ->
                equalStrings((@Nullable String) references[first], (@Nullable String) references[second], budget);
            default -> throw new IllegalStateException("not a column: " + column);
        };
    }

    private static boolean equalStrings(@Nullable String first, @Nullable String second, ProbeBudget budget) {
        var units = first == null ? 0 : first.length();
        return budget.charge(units) && Strings.equalsNullable(first, second);
    }
}
