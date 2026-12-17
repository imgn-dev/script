package be.imgn.script.internal.save;

import org.jspecify.annotations.Nullable;

/// What the decoder reports of a sequence of values (milestone 7 design 4.3, FMT4), in file order, every column
/// whole and checked:
///
/// - [#beginSequence(int, int)] starts `count` values of a type, and [#endSequence()] ends them; a sequence of no
///   values reports nothing between them;
/// - a struct's values are the sequences of its fields, one after the other, in field order, each begun and ended;
///   a struct without fields reports nothing between its begin and its end;
/// - a sum type's, an `Option`'s or a `Result`'s values are a [#tagColumn(byte[])], then, for each variant that
///   some value selects, in variant order, [#beginVariant(int, int)] and the sequences of that variant's fields
///   for the values that select it, in their order;
/// - a leaf type's values are one column: `i32` [#intColumn(int[])], `i64` [#longColumn(long[])], `f32`
///   [#floatColumn(float[])], `bool` [#boolColumn(boolean[])], `string` and `string?` [#stringColumn(String[])],
///   and the references of Java values (index + 1, 0 for `null`), collections (object index + 1, 0 for the type's
///   empty constant), function values (`(n << 2) | f`, design 4.2) and subscriptions (object index)
///   [#referenceColumn(int[])].
///
/// Each method ignores what it receives, so that an implementation overrides what it needs.
public interface SequenceListener {

    default void beginSequence(int type, int count) {}

    default void tagColumn(byte[] tags) {}

    default void beginVariant(int variant, int selectedCount) {}

    default void intColumn(int[] values) {}

    default void longColumn(long[] values) {}

    default void floatColumn(float[] values) {}

    default void boolColumn(boolean[] values) {}

    default void stringColumn(@Nullable String[] values) {}

    default void referenceColumn(int[] references) {}

    default void endSequence() {}
}
