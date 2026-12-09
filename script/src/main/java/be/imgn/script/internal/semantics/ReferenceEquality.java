package be.imgn.script.internal.semantics;

import be.imgn.script.internal.semantics.OperatorTable.BinaryResolution;
import be.imgn.script.internal.syntax.BinaryOperator;
import org.jspecify.annotations.Nullable;

/// Resolves `==` and `!=` on Java references and nullable strings (milestone 3 design 3.3), which the operator
/// table cannot list since they apply to families of types:
///
/// - between declared class types, nullable or not, when one is assignable to the other: identity;
/// - between any nullable value and `null`, in either order: whether the value is `null`;
/// - between `string?` and `string?` or `string`: by content, `null` equal only to `null`.
///
/// Nothing else compares references: not opaque values with each other, nor `string` with a Java class, since the
/// identity of strings and value-based classes depends on JVM caches (design 3.3).
final class ReferenceEquality {

    private ReferenceEquality() {}

    /// Returns how `operator` applies to operands of types `left` and `right`, or `null` if it is not an equality
    /// on references or does not apply to them.
    static @Nullable BinaryResolution resolve(BinaryOperator operator, Type left, Type right) {
        if (operator != BinaryOperator.EQUAL && operator != BinaryOperator.NOT_EQUAL) {
            return null;
        }
        var equal = operator == BinaryOperator.EQUAL;
        if (comparesWithNull(left, right) || comparesDeclaredClasses(left, right)) {
            var bound = equal ? BoundBinaryOperator.REFERENCE_EQUAL : BoundBinaryOperator.REFERENCE_NOT_EQUAL;
            return new BinaryResolution(bound, BuiltinType.BOOL);
        }
        if (comparesNullableStrings(left, right)) {
            var bound =
                    equal ? BoundBinaryOperator.NULLABLE_STRING_EQUAL : BoundBinaryOperator.NULLABLE_STRING_NOT_EQUAL;
            return new BinaryResolution(bound, BuiltinType.BOOL);
        }
        return null;
    }

    private static boolean comparesWithNull(Type left, Type right) {
        return (left == NullType.NULL && right instanceof NullableType)
                || (right == NullType.NULL && left instanceof NullableType);
    }

    /// Returns whether both operands are of declared class types, nullable or not, one assignable to the other.
    private static boolean comparesDeclaredClasses(Type left, Type right) {
        var leftClass = NullableType.nonNullBase(left);
        var rightClass = NullableType.nonNullBase(right);
        return leftClass instanceof JavaClassType
                && rightClass instanceof JavaClassType
                && Assignability.widerOf(leftClass, rightClass) != null;
    }

    /// Returns whether both operands are strings, at least one of them nullable; two `string` values are compared
    /// by the operator table.
    private static boolean comparesNullableStrings(Type left, Type right) {
        var nullable = left instanceof NullableType || right instanceof NullableType;
        return nullable
                && NullableType.nonNullBase(left) == BuiltinType.STRING
                && NullableType.nonNullBase(right) == BuiltinType.STRING;
    }
}
