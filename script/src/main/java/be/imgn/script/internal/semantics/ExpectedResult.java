package be.imgn.script.internal.semantics;

/// The result a host expects from a snippet (milestone 2 design 6.1): a value of one type (or of a type assignable to
/// it, milestone 3 design 3.2), a struct's value as one of its records (milestone 4 design 8.3), no value, or
/// whatever the snippet produces.
public sealed interface ExpectedResult {

    /// No stated type: the snippet's trailing expression, if it has a value, gives the result.
    ExpectedResult ANY = new Any();

    /// Returns the expectation of a result of `type`; the unit type expects no value.
    static ExpectedResult of(Type type) {
        return new Exactly(type);
    }

    /// The snippet must produce a value of `type`, or of a type assignable to it, or no value for the unit type.
    ///
    /// @param type `i32`, `f32`, `bool`, `string`, `string?`, a Java class type, nullable or not, or the unit type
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
}
