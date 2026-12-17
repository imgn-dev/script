package be.imgn.script.internal.semantics;

/// The built-in scalar types (`docs/language/04-types.md` 4.1), plus the unit type of expressions that produce no
/// value and the error type used for recovery.
public enum BuiltinType implements Type {
    I32("i32"),
    /// A 64-bit two's complement integer, a JVM `long`.
    I64("i64"),
    F32("f32"),
    BOOL("bool"),
    STRING("string"),
    /// The type of an expression that produces no value, such as a call of `print`, written `()` (milestone 4
    /// design 3.7): scripts write it only as a type argument, and no expression has a value of it.
    UNIT("()"),
    /// The type of an expression that already has an error; compatible with everything, never reported.
    ERROR("<error>");

    private final String displayName;

    BuiltinType(String displayName) {
        this.displayName = displayName;
    }

    @Override
    public String displayName() {
        return displayName;
    }
}
