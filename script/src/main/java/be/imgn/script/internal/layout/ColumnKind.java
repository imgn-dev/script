package be.imgn.script.internal.layout;

import be.imgn.script.internal.runtime.support.ColumnShape;

/// The kind of a storage's column (milestone 5 design 4.1), which decides its JVM array type and its code in a shape
/// descriptor.
public enum ColumnKind {
    /// A sum type's tag, as a `byte[]`, read with its sign masked.
    TAG(ColumnShape.TAG_CODE),
    /// A `bool` field, as a `boolean[]`.
    BOOL(ColumnShape.BOOL_CODE),
    /// Any other `int` scalar (an `i32`, an `int` pool slot), as an `int[]`.
    INT(ColumnShape.INT_CODE),
    /// A `float` scalar, as a `float[]`.
    FLOAT(ColumnShape.FLOAT_CODE),
    /// A reference scalar, as an `Object[]`.
    REFERENCE(ColumnShape.REFERENCE_CODE);

    private final char code;

    ColumnKind(char code) {
        this.code = code;
    }

    /// Returns the column's code in a shape descriptor: for a reference column holding counted scalars, the
    /// counted class's code replaces it.
    public char code() {
        return code;
    }
}
