package be.imgn.script.internal.runtime.support;

/// The stable merge sort of the sorts of arrays and lists (milestone 6 design 4.2): it orders the indices of the
/// elements by their keys, and the caller then applies that order to every column ([Columns#permute(int[], int)]).
/// It is written here rather than taken from `Arrays.sort`, so that every JDK gives the same order, and it is
/// bottom-up, so that it never recurses, whatever the length.
///
/// The keys are an `int[]` or a `long[]` ordered by value, a `float[]` ordered by [Float#compare(float, float)]
/// (`-0.0` before `0.0`, every NaN after positive infinity), or an `Object[]` of strings ordered by
/// [String#compareTo(String)].
final class KeySort {

    private KeySort() {}

    /// Fills `order` with the indices `0` to `length - 1` sorted stably by `keys`, ascending or, when `descending`,
    /// descending: equal keys keep their order either way. `order` and `scratch` are at least `length` long.
    static void sort(Object keys, boolean descending, int[] order, int[] scratch, int length) {
        for (var index = 0; index < length; index++) {
            order[index] = index;
        }
        var source = order;
        var target = scratch;
        var inScratch = false;
        for (long width = 1; width < length; width *= 2) {
            for (long start = 0; start < length; start += 2 * width) {
                var middle = (int) Math.min(start + width, length);
                var end = (int) Math.min(start + 2 * width, length);
                merge(keys, descending, source, target, (int) start, middle, end);
            }
            var swapped = source;
            source = target;
            target = swapped;
            inScratch = !inScratch;
        }
        if (inScratch) {
            System.arraycopy(source, 0, order, 0, length);
        }
    }

    /// Merges the sorted runs `start` to `middle - 1` and `middle` to `end - 1` of `source` into the same entries
    /// of `target`, taking from the right run only an index whose key comes strictly first, which keeps the sort
    /// stable.
    private static void merge(
            Object keys, boolean descending, int[] source, int[] target, int start, int middle, int end) {
        var left = start;
        var right = middle;
        for (var position = start; position < end; position++) {
            var takeLeft = left < middle && (right >= end || !before(keys, descending, source[right], source[left]));
            if (takeLeft) {
                target[position] = source[left];
                left++;
            } else {
                target[position] = source[right];
                right++;
            }
        }
    }

    /// Returns whether the key of element `first` comes strictly before that of element `second` in the order.
    private static boolean before(Object keys, boolean descending, int first, int second) {
        var comparison = compare(keys, first, second);
        return descending ? comparison > 0 : comparison < 0;
    }

    /// Compares the keys of two elements. An `if` chain rather than a pattern `switch`, which would compile to an
    /// `invokedynamic`, which support classes never use.
    private static int compare(Object keys, int first, int second) {
        if (keys instanceof int[] ints) {
            return Integer.compare(ints[first], ints[second]);
        }
        if (keys instanceof long[] longs) {
            return Long.compare(longs[first], longs[second]);
        }
        if (keys instanceof float[] floats) {
            return Float.compare(floats[first], floats[second]);
        }
        var strings = (Object[]) keys;
        return ((String) strings[first]).compareTo((String) strings[second]);
    }
}
