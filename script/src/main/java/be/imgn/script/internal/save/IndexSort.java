package be.imgn.script.internal.save;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.function.Function;

/// Finds repeated entries of a save's tables (milestone 7 design V4, FMT6) in time linear in the table, whatever
/// the input: names by identity, the reader giving equal strings one object ([SaveInput]), and other entries by
/// sorting their indices with a comparison of the entries, without recursion and without boxing (a bottom-up
/// merge sort, stable), in `n log n` comparisons of entries that cost no more than their own bytes.
final class IndexSort {

    private IndexSort() {}

    /// Returns the indices `0` to `count - 1` sorted by `comparator`, equal entries in index order. Counted as
    /// `count` units of [SaveWork]: the sort's `log n` factor, at most 31 for an `int` count, is not, so that
    /// the count stays linear in the bytes it sorts.
    static int[] sorted(int count, EntryComparator comparator) {
        SaveWork.charge(count + 1L);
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

    /// Returns the first index of `names` whose name occurs at a lower index too, or `-1` if every name is
    /// distinct. The names are strings of one [SaveInput], so equal names are one object.
    static int firstRepeatedName(List<String> names) {
        return firstRepeatedName(names, Function.identity());
    }

    /// Returns the first index of `entries` whose name, as `nameOf` gives it, occurs at a lower index too, or
    /// `-1` if every name is distinct. The names are strings of one [SaveInput], so equal names are one object, met
    /// again in an identity map sized for them.
    static <T> int firstRepeatedName(List<T> entries, Function<T, String> nameOf) {
        var count = entries.size();
        SaveWork.charge(count + 1L);
        // Answers "met before?" only: never iterated.
        var met = new IdentityHashMap<String, Boolean>(count);
        for (var index = 0; index < count; index++) {
            if (met.put(nameOf.apply(entries.get(index)), Boolean.TRUE) != null) {
                return index;
            }
        }
        return -1;
    }

    /// Compares the entries of two indices.
    @FunctionalInterface
    interface EntryComparator {
        int compare(int first, int second);
    }
}
