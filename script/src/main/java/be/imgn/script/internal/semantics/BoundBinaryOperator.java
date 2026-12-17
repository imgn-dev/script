package be.imgn.script.internal.semantics;

/// A binary operator resolved for its operand types (`docs/language/06-expressions.md` 6.2–6.5): each constant
/// says exactly what code to generate.
public enum BoundBinaryOperator {
    I32_ADD,
    I32_SUBTRACT,
    I32_MULTIPLY,
    I32_DIVIDE,
    I32_REMAINDER,
    I32_BIT_AND,
    I32_BIT_OR,
    I32_BIT_XOR,
    I32_SHIFT_LEFT,
    I32_SHIFT_RIGHT,
    I32_SHIFT_RIGHT_UNSIGNED,
    /// The `i64` arithmetic traps on overflow, unlike the `i32` one (`docs/language/06-expressions.md` 6.2).
    I64_ADD,
    I64_SUBTRACT,
    I64_MULTIPLY,
    I64_DIVIDE,
    I64_REMAINDER,
    F32_ADD,
    F32_SUBTRACT,
    F32_MULTIPLY,
    F32_DIVIDE,
    F32_REMAINDER,
    STRING_CONCATENATE,
    I32_LESS,
    I32_LESS_OR_EQUAL,
    I32_GREATER,
    I32_GREATER_OR_EQUAL,
    I32_EQUAL,
    I32_NOT_EQUAL,
    I64_LESS,
    I64_LESS_OR_EQUAL,
    I64_GREATER,
    I64_GREATER_OR_EQUAL,
    I64_EQUAL,
    I64_NOT_EQUAL,
    F32_LESS,
    F32_LESS_OR_EQUAL,
    F32_GREATER,
    F32_GREATER_OR_EQUAL,
    F32_EQUAL,
    F32_NOT_EQUAL,
    BOOL_EQUAL,
    BOOL_NOT_EQUAL,
    STRING_EQUAL,
    STRING_NOT_EQUAL,
    STRING_LESS,
    STRING_LESS_OR_EQUAL,
    STRING_GREATER,
    STRING_GREATER_OR_EQUAL,
    /// `==` on Java references (milestone 3 design 3.3): identity between declared class types, or a nullable value
    /// compared with `null`.
    REFERENCE_EQUAL,
    REFERENCE_NOT_EQUAL,
    /// `==` between `string?` and `string?` or `string` (milestone 3 design 3.3): by content, `null` equal only to
    /// `null`.
    NULLABLE_STRING_EQUAL,
    NULLABLE_STRING_NOT_EQUAL,
    BOOL_AND,
    BOOL_OR,
    /// `&` on two `bool` values, both always evaluated: lowering combines the comparisons of a compound equality with
    /// it (milestone 4 design 7.5), and the binder never produces it.
    BOOL_EAGER_AND
}
