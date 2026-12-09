package be.imgn.script.internal.semantics;

/// The type of a value of a Java class that is not declared and has no declared supertype, or of a Java array
/// (milestone 3 design 2.4): it can be held and passed back to Java, but has no members. Scripts cannot write it;
/// diagnostics show it as `<opaque com.example.Handle>`.
///
/// @param javaClass the class of the values, a boundary type of the engine or an array type
public record OpaqueType(Class<?> javaClass) implements Type {

    @Override
    public String displayName() {
        return "<opaque " + javaClass.getTypeName() + ">";
    }
}
