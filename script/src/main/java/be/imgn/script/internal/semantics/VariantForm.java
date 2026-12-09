package be.imgn.script.internal.semantics;

/// How a variant of a sum type declares its fields (milestone 4 design 2.1): `Hit { damage: i32 }`, `Heal(i32)` or
/// `Miss`.
public enum VariantForm {
    /// Fields with names, in braces.
    NAMED,
    /// Fields named by their position, in parentheses.
    POSITIONAL,
    /// No fields.
    UNIT
}
