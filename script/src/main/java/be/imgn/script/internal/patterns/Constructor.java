package be.imgn.script.internal.patterns;

import be.imgn.script.internal.java.DeclaredClass;

/// A constructor of the usefulness algorithm (milestone 4 design 4.6): a way a value of a column's type is built,
/// with as many sub-columns as it has arguments. A pattern either names a constructor and gives patterns for its
/// arguments, or is a wildcard.
///
/// Constructors are compared with `equals`: two patterns with equal constructors match the same values at the head,
/// except for [Interval]s, which [#covers(Constructor)] compares by inclusion.
sealed interface Constructor {

    /// Returns whether every value this constructor, as the head of a pattern, matches at the head of a value built
    /// by `other` matches it too: an interval containing `other`, or a constructor equal to it.
    default boolean covers(Constructor other) {
        return equals(other);
    }

    /// The one constructor of a struct and of `()`, with the struct's fields as arguments.
    record Single() implements Constructor {}

    /// A variant of a sum type, an `Option` or a `Result`, by its tag, with the variant's fields as arguments.
    record Tag(int tag) implements Constructor {}

    /// `true` or `false`.
    record BoolValue(boolean value) implements Constructor {}

    /// The `i32` values from `low` to `high`, both included: a literal, a range, or one of the disjoint intervals
    /// that [IntervalSplit] splits a column into.
    record Interval(int low, int high) implements Constructor {

        @Override
        public boolean covers(Constructor other) {
            return other instanceof Interval(var otherLow, var otherHigh) && low <= otherLow && otherHigh <= high;
        }
    }

    /// `null`, on a nullable column.
    record Null() implements Constructor {}

    /// Every value but `null`, on a nullable column, with the non-null value as its argument (design 4.3).
    record NonNull() implements Constructor {}

    /// A constant of a declared Java enum, by name.
    record EnumConstant(String name) implements Constructor {}

    /// An `f32` literal, compared by identity, as the record's `equals` compares floats: NaN equals NaN, `0.0` does
    /// not equal `-0.0`.
    record FloatValue(float value) implements Constructor {}

    /// A range of `f32` values. Ranges are not compared with each other nor with literals: two patterns cover each
    /// other only when they are the same range (design 4.6, "Precision").
    record FloatInterval(float low, float high, boolean inclusive) implements Constructor {}

    /// A string literal.
    record StringValue(String value) implements Constructor {}

    /// A range of strings, compared as [FloatInterval]s are.
    record StringInterval(String low, String high, boolean inclusive) implements Constructor {}

    /// A type pattern that tests for `type` on a column whose class is not a subtype of `type`. Type patterns are
    /// compared by the class they name, as literals are, so a column of them is never complete: a missed warning is
    /// possible, never a false one.
    record ClassTest(DeclaredClass type) implements Constructor {}
}
