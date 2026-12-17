package be.imgn.script.internal.layout;

/// The JVM kind of a scalar (milestone 4 design 7.1), which decides the local slots, the return register and the pool
/// of a sum type it uses.
public enum ScalarKind {
    /// An `int`: an `i32`, a `bool` or a tag.
    INT,
    /// A `float`: an `f32`.
    FLOAT,
    /// A reference: a `string`, or an object of a Java class.
    REFERENCE,
    /// A `long`: an `i64`.
    LONG;

    private static final int LONG_POSITION = 3;

    /// Returns its position among the kinds, from 0: what indexes an array with an entry per kind.
    public int position() {
        return switch (this) {
            case INT -> 0;
            case FLOAT -> 1;
            case REFERENCE -> 2;
            case LONG -> LONG_POSITION;
        };
    }
}
