package be.imgn.script.internal.save;

import java.util.List;

/// Sorts the indices of a table's entries by a comparison of the entries, without recursion and without boxing
/// (a bottom-up merge sort, stable): what the decoder finds repeated names and repeated types with (milestone 7
/// design V4, FMT6), in time `n log n` and memory linear in the table, whatever the input.
final class IndexSort {

    /// The most entries of a table compared pair by pair rather than sorted.
    private static final int SHORT_TABLE = 16;

    private IndexSort() {}

    private static int firstRepeatedPairwise(int count, EntryComparator comparator) {
        for (var later = 1; later < count; later++) {
            for (var earlier = 0; earlier < later; earlier++) {
                if (comparator.compare(earlier, later) == 0) {
                    return later;
                }
            }
        }
        return -1;
    }

    /// Returns the indices `0` to `count - 1` sorted by `comparator`, equal entries in index order.
    static int[] sorted(int count, EntryComparator comparator) {
        var indices = new int[count];
        for (var index = 0; index < count; index++) {
            indices[index] = index;
        }
        var buffer = new int[count];
        for (var width = 1; width < count; width *= 2) {
            for (var start = 0; start < count - width; start += 2 * width) {
                var middle = start + width;
                var end = (int) Math.min((long) start + 2L * width, count);
                merge(indices, buffer, start, middle, end, comparator);
            }
        }
        return indices;
    }

    private static void merge(int[] indices, int[] buffer, int start, int middle, int end, EntryComparator comparator) {
        System.arraycopy(indices, start, buffer, start, end - start);
        var left = start;
        var right = middle;
        for (var target = start; target < end; target++) {
            var takeLeft = right >= end || (left < middle && comparator.compare(buffer[left], buffer[right]) <= 0);
            if (takeLeft) {
                indices[target] = buffer[left];
                left++;
            } else {
                indices[target] = buffer[right];
                right++;
            }
        }
    }

    /// Returns the first index, in index order, whose entry equals an earlier one by `comparator`, or `-1` if every
    /// entry is distinct. A short table is compared pair by pair, allocating nothing.
    static int firstRepeated(int count, EntryComparator comparator) {
        if (count <= SHORT_TABLE) {
            return firstRepeatedPairwise(count, comparator);
        }
        var sorted = sorted(count, comparator);
        var first = -1;
        for (var position = 1; position < count; position++) {
            var repeated = sorted[position];
            var equalToPrevious = comparator.compare(sorted[position - 1], repeated) == 0;
            if (equalToPrevious && (first < 0 || repeated < first)) {
                first = repeated;
            }
        }
        return first;
    }

    /// Returns the first index of `names` whose name occurs at a lower index too, or `-1` if every name is
    /// distinct.
    static int firstRepeatedName(List<String> names) {
        return firstRepeated(names.size(), (first, second) -> names.get(first).compareTo(names.get(second)));
    }

    /// Compares the entries of two indices.
    @FunctionalInterface
    interface EntryComparator {
        int compare(int first, int second);
    }
}
