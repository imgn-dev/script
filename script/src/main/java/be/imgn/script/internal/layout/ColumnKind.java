package be.imgn.script.internal.layout;

import be.imgn.script.internal.runtime.support.ColumnShape;
import java.lang.classfile.TypeKind;

/// The kind of a storage's column (milestone 5 design 4.1), which decides its JVM array type and its code in a shape
/// descriptor.
public enum ColumnKind {
    /// A sum type's tag, as a `byte[]`, read with its sign masked.
    TAG(ColumnShape.TAG_CODE, TypeKind.BYTE),
    /// A `bool` field, as a `boolean[]`.
    BOOL(ColumnShape.BOOL_CODE, TypeKind.BYTE),
    /// Any other `int` scalar (an `i32`, an `int` pool slot), as an `int[]`.
    INT(ColumnShape.INT_CODE, TypeKind.INT),
    /// A `float` scalar, as a `float[]`.
    FLOAT(ColumnShape.FLOAT_CODE, TypeKind.FLOAT),
    /// A `long` scalar, as a `long[]`.
    LONG(ColumnShape.LONG_CODE, TypeKind.LONG),
    /// A reference scalar, as an `Object[]`.
    REFERENCE(ColumnShape.REFERENCE_CODE, TypeKind.REFERENCE);

    private final char code;
    private final TypeKind arrayKind;

    ColumnKind(char code, TypeKind arrayKind) {
        this.code = code;
        this.arrayKind = arrayKind;
    }

    /// Returns the column's code in a shape descriptor: for a reference column holding counted scalars, the
    /// counted class's code replaces it.
    public char code() {
        return code;
    }

    /// Returns the kind of the column's array elements, as its loads and stores take it: `BYTE` for a tag and for
    /// a `bool`, whose `boolean[]` the byte instructions read and write.
    public TypeKind arrayKind() {
        return arrayKind;
    }
}
