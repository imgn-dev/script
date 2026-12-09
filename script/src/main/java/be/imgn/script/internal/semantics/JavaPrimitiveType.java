package be.imgn.script.internal.semantics;

/// The type of a Java `long`, `double`, `short`, `byte` or `char` value (milestone 3 design 4.5), which only a few
/// positions accept. Scripts cannot write it; diagnostics show its Java name, such as `long`.
///
/// @param kind which primitive type
public record JavaPrimitiveType(JavaPrimitiveKind kind) implements Type {

    @Override
    public String displayName() {
        return kind.javaName();
    }
}
