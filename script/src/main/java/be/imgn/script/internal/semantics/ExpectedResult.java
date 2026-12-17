package be.imgn.script.internal.semantics;

/// The result a host expects from a snippet (milestone 2 design 6.1): a value of one type (or of a type assignable to
/// it, milestone 3 design 3.2), a struct's value as one of its records (milestone 4 design 8.3), no value,
/// whatever the snippet produces, or whatever it produces for a console to show (milestone 9 design 5.2).
public sealed interface ExpectedResult {

    /// No stated type: the snippet's trailing expression, if it has a value, gives the result.
    ExpectedResult ANY = new Any();

    /// A console's: the snippet's trailing expression, if it has a value, of any type, is kept for the console to
    /// show.
    ExpectedResult CONSOLE = new Console();

    /// Returns the expectation of a result of `type`; the unit type expects no value.
    static ExpectedResult of(Type type) {
        return new Exactly(type);
    }

    /// The snippet must produce a value of `type`, or of a type assignable to it, or no value for the unit type.
    ///
    /// @param type `i32`, `i64`, `f32`, `bool`, `string`, `string?`, a Java class type, nullable or not, or the
    ///     unit type
    record Exactly(Type type) implements ExpectedResult {}

    /// The snippet must produce a value of the struct type `struct`, which the host receives as an instance of
    /// `record`, a record declared or mapped as that struct. Two records of one struct are two expectations, so
    /// that each has its own cache entries and its own class.
    ///
    /// @param struct the struct type
    /// @param record the record class the host receives
    record AsRecord(Type struct, Class<? extends Record> record) implements ExpectedResult {}

    /// The snippet has no stated type.
    record Any() implements ExpectedResult {}

    /// The snippet has no stated type, and its value, of any type the language has, collections, sum types and
    /// function values included, is assigned to the hidden module variable [BoundSnippet#CONSOLE_RESULT] of its
    /// own unit, which the console renders and then empties; the snippet's method returns nothing.
    record Console() implements ExpectedResult {}
}
