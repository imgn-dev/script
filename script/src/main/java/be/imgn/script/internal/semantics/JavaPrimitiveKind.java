package be.imgn.script.internal.semantics;

/// The Java primitive types that are not script types (milestone 3 design 4.5): their values come from Java and must
/// be converted before scripts use them.
public enum JavaPrimitiveKind {
    DOUBLE(double.class, "'f32.fromDouble'"),
    SHORT(short.class, "'i32.fromShort'"),
    BYTE(byte.class, "'i32.fromByte'"),
    CHAR(char.class, "'i32.fromChar'");

    private final Class<?> javaClass;
    private final String conversionForms;

    JavaPrimitiveKind(Class<?> javaClass, String conversionForms) {
        this.javaClass = javaClass;
        this.conversionForms = conversionForms;
    }

    /// Returns the primitive class, such as `double.class`.
    public Class<?> javaClass() {
        return javaClass;
    }

    /// Returns the Java name of the type, such as `double`.
    public String javaName() {
        return javaClass.getName();
    }

    /// Returns the result forms that convert a value of this type to a script type (design 4.5), as diagnostics
    /// list them: `'f32.fromDouble'`.
    public String conversionForms() {
        return conversionForms;
    }
}
