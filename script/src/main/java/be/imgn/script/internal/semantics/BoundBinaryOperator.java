package be.imgn.script.internal.semantics;

/// A binary operator resolved for its operand types (LANGUAGE.md 6.2–6.5): each constant says exactly what code to
/// generate.
public enum BoundBinaryOperator {
    I32_ADD,
    I32_SUBTRACT,
    I32_MULTIPLY,
    I32_DIVIDE,
    I32_REMAINDER,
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
    BOOL_AND,
    BOOL_OR
}
