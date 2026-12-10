package be.imgn.script.internal.patterns;

import be.imgn.script.internal.patterns.Constructor.Interval;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;

/// The disjoint intervals of an `i32` column (milestone 4 design 4.6): the values from `i32.min` to `i32.max`,
/// split at every bound of the column's literals and ranges, so that each pattern of the column either contains an
/// interval or is disjoint from it, and all the values of one interval are alike for the column.
final class IntervalSplit {

    private final List<Interval> intervals;

    private IntervalSplit(List<Interval> intervals) {
        this.intervals = intervals;
    }

    /// Splits the `i32` values at the bounds of `bounds`: before each interval's low value and after its high one.
    static IntervalSplit of(Collection<Interval> bounds) {
        var starts = new TreeSet<Long>();
        starts.add((long) Integer.MIN_VALUE);
        for (var interval : bounds) {
            starts.add((long) interval.low());
            starts.add((long) interval.high() + 1);
        }
        var intervals = new ArrayList<Interval>();
        Long start = null;
        for (var next : starts) {
            if (start != null) {
                intervals.add(new Interval(start.intValue(), (int) (next - 1)));
            }
            start = next;
        }
        if (start != null && start <= Integer.MAX_VALUE) {
            intervals.add(new Interval(start.intValue(), Integer.MAX_VALUE));
        }
        return new IntervalSplit(List.copyOf(intervals));
    }

    /// Returns the intervals, in ascending order, which together hold every `i32` value once.
    List<Interval> intervals() {
        return intervals;
    }

    /// Returns the intervals that lie within `range`, which must be a union of them, in ascending order.
    List<Interval> within(Interval range) {
        var inside = new ArrayList<Interval>();
        for (var interval : intervals) {
            if (range.covers(interval)) {
                inside.add(interval);
            }
        }
        return inside;
    }

    /// Returns the first interval, in ascending order, that none of `covering` contains, or `null` if they cover
    /// every value. Each of `covering` must be a union of the intervals.
    @Nullable
    Interval firstUncovered(Collection<Interval> covering) {
        var byLow = new ArrayList<>(covering);
        byLow.sort(Comparator.comparingInt(Interval::low));
        var next = 0;
        var highestCovered = (long) Integer.MIN_VALUE - 1;
        for (var interval : intervals) {
            while (next < byLow.size() && byLow.get(next).low() <= interval.low()) {
                highestCovered = Math.max(highestCovered, byLow.get(next).high());
                next++;
            }
            if (highestCovered < interval.low()) {
                return interval;
            }
        }
        return null;
    }
}
