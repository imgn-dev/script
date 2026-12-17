package be.imgn.script.internal.patterns;

import be.imgn.script.internal.patterns.Constructor.Cell;
import be.imgn.script.internal.patterns.Constructor.FloatInterval;
import be.imgn.script.internal.patterns.Constructor.FloatValue;
import be.imgn.script.internal.patterns.Constructor.LongInterval;
import be.imgn.script.internal.patterns.Constructor.StringInterval;
import be.imgn.script.internal.patterns.Constructor.StringValue;
import be.imgn.script.internal.semantics.TypeRelations;

/// The relations between the patterns of a column that the decision tree tests one at a time, by binary tests
/// (milestone 4 design 7.7): `i64` and `f32` literals and ranges, string ranges, and type patterns, which
/// overlap. A binary test of a pattern keeps, on its *yes* path, the rows whose pattern [#contains] the tested one
/// (without their test), and drops those [#disjoint] from it; on its *no* path, it drops the rows whose pattern the
/// tested one contains. Each relation is answered `true` only when it surely holds, so a row is never dropped wrongly.
final class ValueSets {

    private ValueSets() {}

    /// Returns whether every value `inner` matches, `outer` matches too.
    static boolean contains(Constructor outer, Constructor inner) {
        return switch (outer) {
            case Cell(var outerClass) ->
                inner instanceof Cell(var innerClass)
                        && outerClass.javaClass().isAssignableFrom(innerClass.javaClass());
            case LongInterval range -> range.covers(inner);
            case FloatInterval range -> floatRangeContains(range, inner);
            case StringInterval range -> stringRangeContains(range, inner);
            default -> outer.equals(inner);
        };
    }

    /// Returns whether no value matches both `first` and `second`.
    static boolean disjoint(Constructor first, Constructor second) {
        return switch (first) {
            case Cell(var firstClass) ->
                second instanceof Cell(var secondClass)
                        && TypeRelations.provablyDisjoint(firstClass.javaClass(), secondClass.javaClass());
            case LongInterval(var low, var high) ->
                second instanceof LongInterval(var otherLow, var otherHigh) && (high < otherLow || otherHigh < low);
            case FloatValue literal -> floatDisjoint(literal, second);
            case FloatInterval range -> floatDisjoint(range, second);
            case StringValue literal -> stringDisjoint(literal, second);
            case StringInterval range -> stringDisjoint(range, second);
            default -> false;
        };
    }

    private static boolean floatRangeContains(FloatInterval range, Constructor inner) {
        return switch (inner) {
            case FloatValue(var value) -> inRange(range, value);
            case FloatInterval other ->
                range.low() <= other.low()
                        && highContains(range.high(), range.inclusive(), other.high(), other.inclusive());
            default -> false;
        };
    }

    private static boolean floatDisjoint(Constructor first, Constructor second) {
        return switch (second) {
            case FloatValue literal when first instanceof FloatValue -> !first.equals(literal);
            case FloatValue(var value) when first instanceof FloatInterval range -> !inRange(range, value);
            case FloatInterval range when first instanceof FloatValue(var value) -> !inRange(range, value);
            case FloatInterval range when first instanceof FloatInterval other -> rangesApart(range, other);
            default -> false;
        };
    }

    /// Returns whether `value` lies in `range`, with IEEE comparisons, which NaN fails and which put `-0.0` in a
    /// range from `0.0`.
    private static boolean inRange(FloatInterval range, float value) {
        var belowHigh = range.inclusive() ? value <= range.high() : value < range.high();
        return range.low() <= value && belowHigh;
    }

    /// Returns whether a range whose upper bound is `high` contains, at the top, a range whose upper bound is
    /// `otherHigh`, each bound included in its range when its flag says so.
    private static boolean highContains(float high, boolean inclusive, float otherHigh, boolean otherInclusive) {
        return otherHigh < high || (otherHigh == high && (inclusive || !otherInclusive));
    }

    /// Returns whether two `f32` ranges share no value: one ends below where the other starts.
    private static boolean rangesApart(FloatInterval first, FloatInterval second) {
        return endsBefore(first.high(), first.inclusive(), second.low())
                || endsBefore(second.high(), second.inclusive(), first.low());
    }

    private static boolean endsBefore(float high, boolean inclusive, float low) {
        return high < low || (high == low && !inclusive);
    }

    private static boolean stringRangeContains(StringInterval range, Constructor inner) {
        return switch (inner) {
            case StringValue(var value) -> inStringRange(range, value);
            case StringInterval other ->
                range.low().compareTo(other.low()) <= 0
                        && stringHighContains(range.high(), range.inclusive(), other.high(), other.inclusive());
            default -> false;
        };
    }

    private static boolean stringDisjoint(Constructor first, Constructor second) {
        return switch (second) {
            case StringValue literal when first instanceof StringValue -> !first.equals(literal);
            case StringValue(var value) when first instanceof StringInterval range -> !inStringRange(range, value);
            case StringInterval range when first instanceof StringValue(var value) -> !inStringRange(range, value);
            case StringInterval range when first instanceof StringInterval other -> stringRangesApart(range, other);
            default -> false;
        };
    }

    private static boolean inStringRange(StringInterval range, String value) {
        var toHigh = value.compareTo(range.high());
        var belowHigh = range.inclusive() ? toHigh <= 0 : toHigh < 0;
        return range.low().compareTo(value) <= 0 && belowHigh;
    }

    private static boolean stringHighContains(
            String high, boolean inclusive, String otherHigh, boolean otherInclusive) {
        var order = otherHigh.compareTo(high);
        return order < 0 || (order == 0 && (inclusive || !otherInclusive));
    }

    private static boolean stringRangesApart(StringInterval first, StringInterval second) {
        return stringEndsBefore(first.high(), first.inclusive(), second.low())
                || stringEndsBefore(second.high(), second.inclusive(), first.low());
    }

    private static boolean stringEndsBefore(String high, boolean inclusive, String low) {
        var order = high.compareTo(low);
        return order < 0 || (order == 0 && !inclusive);
    }
}
