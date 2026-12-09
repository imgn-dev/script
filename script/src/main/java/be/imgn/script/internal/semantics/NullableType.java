package be.imgn.script.internal.semantics;

/// The type of a reference that may be `null` (milestone 3 design 3.1): `Monster?`, `string?`, or a nullable opaque
/// type. Only Java values can be `null`, so the base is a Java class type, an opaque type or `string`.
///
/// @param base the type of the value when it is not `null`
public record NullableType(Type base) implements Type {

    public NullableType {
        if (!canBeNullable(base)) {
            throw new IllegalArgumentException("'" + base.displayName() + "' cannot be nullable");
        }
    }

    /// Returns whether `type` can be the base of a nullable type: a Java class type, an opaque type or `string`.
    public static boolean canBeNullable(Type type) {
        return type instanceof JavaClassType || type instanceof OpaqueType || type == BuiltinType.STRING;
    }

    /// Returns the type of the non-null values of `type`: the base of a nullable type, `type` itself otherwise.
    public static Type nonNullBase(Type type) {
        return type instanceof NullableType(var base) ? base : type;
    }

    @Override
    public String displayName() {
        return base.displayName() + "?";
    }
}
