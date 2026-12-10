package be.imgn.script.internal.semantics;

import org.jspecify.annotations.Nullable;

/// Which values a place of a type accepts (milestone 3 design 3.2): a value of the same type, of a subtype, a
/// non-null value where a nullable one is expected, and `null` where a nullable value is expected. The script types
/// of milestone 2 are assignable only to themselves, so no implicit conversion exists between them.
///
/// The subtypes come from Java (design 2.2, 2.4): a declared class type is a subtype of a declared class type of a
/// Java supertype; an opaque type, a declared class type or `string` is a subtype of an opaque type of a Java
/// supertype; and an opaque type is a subtype of a declared class type of a Java supertype. The type arguments of
/// `Option` and `Result` are invariant (milestone 4 design 3.2): their layouts differ.
final class Assignability {

    private Assignability() {}

    /// Returns whether a value of type `from` can be used where a value of type `to` is expected. A value of type
    /// `never`, which is never made, can be used anywhere (milestone 4 design 3.5). The error type is not special
    /// here: callers suppress diagnostics about it themselves.
    static boolean isAssignable(Type from, Type to) {
        if (from.equals(to) || from == NeverType.NEVER) {
            return true;
        }
        if (to instanceof NullableType(var base)) {
            return from == NullType.NULL || isNonNullAssignable(NullableType.nonNullBase(from), base);
        }
        return isNonNullAssignable(from, to);
    }

    /// Returns the wider of two types when one is assignable to the other (the type of an `if` whose branches have
    /// these types), or `null` when neither is.
    static @Nullable Type widerOf(Type first, Type second) {
        if (isAssignable(second, first)) {
            return first;
        }
        return isAssignable(first, second) ? second : null;
    }

    /// Returns whether a value of the non-null type `from` is assignable to the non-null type `to`. A nullable
    /// `from`, whose values may be `null`, is assignable to no non-null type.
    private static boolean isNonNullAssignable(Type from, Type to) {
        if (from.equals(to)) {
            return true;
        }
        var fromClass = javaClassOf(from);
        if (fromClass == null) {
            return false;
        }
        return switch (to) {
            case JavaClassType(var declaredClass) ->
                from != BuiltinType.STRING && declaredClass.javaClass().isAssignableFrom(fromClass);
            case OpaqueType(var opaqueClass) -> opaqueClass.isAssignableFrom(fromClass);
            default -> false;
        };
    }

    /// Returns the Java class of the values of a reference type that can be a subtype of a Java class type, or
    /// `null` for any other type.
    private static @Nullable Class<?> javaClassOf(Type type) {
        return switch (type) {
            case JavaClassType(var declaredClass) -> declaredClass.javaClass();
            case OpaqueType(var opaqueClass) -> opaqueClass;
            case BuiltinType.STRING -> String.class;
            default -> null;
        };
    }
}
