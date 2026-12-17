package be.imgn.script.internal.save;

import be.imgn.script.internal.layout.Limits;
import be.imgn.script.internal.runtime.support.Floats;
import be.imgn.script.internal.runtime.support.KeyEquality;
import be.imgn.script.internal.runtime.support.MapStorage;
import be.imgn.script.internal.runtime.support.ProbeBudget;
import be.imgn.script.internal.runtime.support.Strings;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// Collects the keys of a saved map as the decoder reads their sequence, and finds a repeated one with
/// [MapStorage]'s budgeted index builder (milestone 7 design V9, plan refinement 5).
///
/// Each key's scalars (tags, `i32`, `f32` key bits, `bool`, strings) are taken in its logical order: the order of
/// its sequence, by field and selected variant. Its hash is [MapStorage]'s formula, `h = 31 * h + s`, over those
/// scalars, so equal keys hash equally; the hash only decides where probes look. A key alone in its variant at
/// some level equals no other key, so the scalars below are not kept: what is kept per scalar is a part of a
/// column at least two keys share. Equality compares the scalars by the identity rule, and charges the budget one
/// unit per scalar and one per string unit it compares.
///
/// One collector serves every map of a decoding, [#begin(int)] resetting it; its per-depth arrays are allocated
/// once.
final class SavedKeys implements SequenceListener, KeyEquality {

    private static final int HASH_FACTOR = 31;

    /// The most variants of a sum type, so of tags ([Limits#MAX_VARIANTS]).
    private static final int TAGS = Limits.MAX_VARIANTS;

    /// The bits of a tag, read from a `byte` with its sign masked.
    private static final int TAG_MASK = 0xFF;
    private static final int DEPTH = Limits.MAX_NESTING + 1;
    /// The selections, as entry numbers, of the sequences open at each depth; `null` for none kept.
    private final int[] @Nullable [] selections = new int[DEPTH][];

    /// The tags of the sum-typed sequences open at each depth.
    private final byte[] @Nullable [] tags = new byte[DEPTH][];

    /// The selection of the variant entered last at each depth.
    private final int[] @Nullable [] variantSelections = new int[DEPTH][];

    /// The kept entries of the sum-typed sequence open at each depth, by variant, each variant's in entry order:
    /// one pass over the tags, rather than one per variant entered.
    private final int[] @Nullable [] byVariant = new int[DEPTH][];

    /// Where each variant's entries start in [#byVariant] at each depth, and end at the next variant's start;
    /// allocated once per depth.
    private final int[] @Nullable [] variantStarts = new int[DEPTH][];

    private int depth;
    private int count;
    private int[] hashes = new int[0];
    private int[] allEntries = new int[0];
    private boolean[] unique = new boolean[0];
    private List<Column> columns = new ArrayList<>();
    private int[] starts = new int[0];
    private int[] scalars = new int[0];
    private boolean[] stringScalars = new boolean[0];
    private @Nullable String[] strings = new String[0];

    /// Begins the keys of a map of `count` entries, at least two.
    void begin(int count) {
        this.count = count;
        depth = 0;
        hashes = new int[count];
        allEntries = new int[count];
        for (var entry = 0; entry < count; entry++) {
            allEntries[entry] = entry;
        }
        unique = new boolean[count];
        columns = new ArrayList<>();
    }

    @Override
    public void beginSequence(int type, int sequenceCount) {
        selections[depth] = depth == 0 ? allEntries : innerSelection(depth - 1);
        tags[depth] = null;
        depth++;
    }

    /// Returns the selection of a sequence inside the one open at `outer`: the variant's if it is sum-typed, else
    /// its own.
    private int @Nullable [] innerSelection(int outer) {
        return tags[outer] != null ? variantSelections[outer] : selections[outer];
    }

    @Override
    public void tagColumn(byte[] values) {
        var level = depth - 1;
        tags[level] = values;
        variantSelections[level] = null;
        var selection = selections[level];
        if (selection != null) {
            columns.add(new Column(selection, values));
            for (var index = 0; index < values.length; index++) {
                mix(selection, index, values[index]);
            }
            sortByVariant(level, selection, values);
        }
    }

    /// Sorts the entries `selection` by their variants `values`, stably, into [#byVariant] at `level`: a tag is
    /// read unsigned, a variant numbered 128 or more being a negative `byte`.
    private void sortByVariant(int level, int[] selection, byte[] values) {
        var starts = variantStarts[level];
        if (starts == null) {
            starts = new int[TAGS + 1];
            variantStarts[level] = starts;
        }
        Arrays.fill(starts, 0);
        var variants = 0;
        for (var value : values) {
            var tag = value & TAG_MASK;
            starts[tag + 1]++;
            variants = Math.max(variants, tag + 1);
        }
        for (var tag = 0; tag < TAGS; tag++) {
            starts[tag + 1] += starts[tag];
        }
        var sorted = new int[values.length];
        var cursors = Arrays.copyOf(starts, variants);
        for (var index = 0; index < values.length; index++) {
            sorted[cursors[values[index] & TAG_MASK]++] = selection[index];
        }
        byVariant[level] = sorted;
    }

    @Override
    public void beginVariant(int variant, int selectedCount) {
        var level = depth - 1;
        var sorted = byVariant[level];
        var starts = variantStarts[level];
        if (selections[level] == null || tags[level] == null || sorted == null || starts == null) {
            variantSelections[level] = null;
            return;
        }
        var selected = Arrays.copyOfRange(sorted, starts[variant], starts[variant + 1]);
        if (selectedCount == 1) {
            unique[selected[0]] = true;
            variantSelections[level] = null;
        } else {
            variantSelections[level] = selected;
        }
    }

    @Override
    public void intColumn(int[] values) {
        var selection = selections[depth - 1];
        if (selection != null) {
            columns.add(new Column(selection, values));
            for (var index = 0; index < values.length; index++) {
                mix(selection, index, values[index]);
            }
        }
    }

    /// Keeps an `i64` column as two `int` columns, its low halves and its high halves: two keys are equal when both
    /// halves are.
    @Override
    public void longColumn(long[] values) {
        var selection = selections[depth - 1];
        if (selection != null) {
            var lows = new int[values.length];
            var highs = new int[values.length];
            for (var index = 0; index < values.length; index++) {
                lows[index] = (int) values[index];
                highs[index] = (int) (values[index] >>> Integer.SIZE);
                mix(selection, index, lows[index]);
                mix(selection, index, highs[index]);
            }
            columns.add(new Column(selection, lows));
            columns.add(new Column(selection, highs));
        }
    }

    @Override
    public void floatColumn(float[] values) {
        var selection = selections[depth - 1];
        if (selection != null) {
            var bits = new int[values.length];
            for (var index = 0; index < values.length; index++) {
                bits[index] = Floats.keyBits(values[index]);
                mix(selection, index, bits[index]);
            }
            columns.add(new Column(selection, bits));
        }
    }

    @Override
    public void boolColumn(boolean[] values) {
        var selection = selections[depth - 1];
        if (selection != null) {
            columns.add(new Column(selection, values));
            for (var index = 0; index < values.length; index++) {
                mix(selection, index, values[index] ? 1 : 0);
            }
        }
    }

    @Override
    public void stringColumn(@Nullable String[] values) {
        var selection = selections[depth - 1];
        if (selection != null) {
            columns.add(new Column(selection, values));
            for (var index = 0; index < values.length; index++) {
                mix(selection, index, Strings.hashNullable(values[index]));
            }
        }
    }

    @Override
    public void referenceColumn(int[] references) {
        throw new IllegalStateException("a key type holds no reference");
    }

    @Override
    public void endSequence() {
        depth--;
    }

    private void mix(int[] selection, int index, int scalar) {
        var entry = selection[index];
        hashes[entry] = HASH_FACTOR * hashes[entry] + scalar;
    }

    /// Returns the first entry whose key equals an earlier one's, [MapStorage#KEYS_INDEXED] if they are distinct, or
    /// [MapStorage#BUDGET_EXHAUSTED], indexing the keys with `budget`.
    int findRepeated(ProbeBudget budget) {
        flatten();
        var index = MapStorage.loadingIndex(count);
        return MapStorage.indexLoadedKeys(index, hashes, count, this, budget);
    }

    /// Lays each key's kept scalars out one after the other: those of entry `e` are `scalars[starts[e]]` to
    /// `scalars[starts[e + 1] - 1]`, a string's scalar being its index in `strings`, marked in `stringScalars`.
    private void flatten() {
        starts = new int[count + 1];
        var stringCount = 0;
        for (var column : columns) {
            var length = column.length();
            for (var index = 0; index < length; index++) {
                starts[column.selection()[index] + 1]++;
            }
            if (column.values() instanceof String[]) {
                stringCount += length;
            }
        }
        for (var entry = 0; entry < count; entry++) {
            starts[entry + 1] += starts[entry];
        }
        scalars = new int[starts[count]];
        stringScalars = new boolean[starts[count]];
        strings = new String[stringCount];
        var cursors = Arrays.copyOf(starts, count);
        var nextString = 0;
        for (var column : columns) {
            for (var index = 0; index < column.length(); index++) {
                var entry = column.selection()[index];
                if (column.values() instanceof @Nullable String[] texts) {
                    strings[nextString] = texts[index];
                    scalars[cursors[entry]] = nextString;
                    stringScalars[cursors[entry]] = true;
                    nextString++;
                } else {
                    scalars[cursors[entry]] = column.scalarAt(index);
                }
                cursors[entry]++;
            }
        }
        columns = new ArrayList<>();
    }

    @Override
    public boolean equalKeys(int first, int second, ProbeBudget budget) {
        if (unique[first] || unique[second]) {
            return false;
        }
        var length = starts[first + 1] - starts[first];
        if (length != starts[second + 1] - starts[second]) {
            return false;
        }
        for (var offset = 0; offset < length; offset++) {
            if (!budget.charge(1) || !equalScalars(starts[first] + offset, starts[second] + offset, budget)) {
                return false;
            }
        }
        return true;
    }

    /// Returns whether the scalars `first` and `second`, of the same kind since the scalars before them are equal,
    /// are equal, charging `budget` the units of two strings of equal length.
    private boolean equalScalars(int first, int second, ProbeBudget budget) {
        if (!stringScalars[first]) {
            return scalars[first] == scalars[second];
        }
        var firstString = strings[scalars[first]];
        var secondString = strings[scalars[second]];
        if (firstString != null && secondString != null && firstString.length() == secondString.length()) {
            budget.charge(firstString.length());
        }
        return Strings.equalsNullable(firstString, secondString);
    }

    /// A column of scalars of the keys, kept: its values, a `byte[]` of tags, an `int[]` of `i32` values or `f32`
    /// key bits, a `boolean[]` or a `String[]`, and the entry each belongs to.
    private static final class Column {

        private final int[] selection;
        private final Object values;

        Column(int[] selection, Object values) {
            this.selection = selection;
            this.values = values;
        }

        int[] selection() {
            return selection;
        }

        Object values() {
            return values;
        }

        int length() {
            return switch (values) {
                case byte[] bytes -> bytes.length;
                case int[] ints -> ints.length;
                case boolean[] booleans -> booleans.length;
                default -> ((Object[]) values).length;
            };
        }

        int scalarAt(int index) {
            return switch (values) {
                case byte[] bytes -> bytes[index];
                case int[] ints -> ints[index];
                default -> ((boolean[]) values)[index] ? 1 : 0;
            };
        }
    }
}
