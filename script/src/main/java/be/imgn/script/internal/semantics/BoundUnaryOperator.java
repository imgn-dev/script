package be.imgn.script.internal.semantics;

/// A prefix operator resolved for its operand type.
public enum BoundUnaryOperator {
    I32_NEGATE,
    F32_NEGATE,
    BOOL_NOT,
    I32_BIT_NOT
}
