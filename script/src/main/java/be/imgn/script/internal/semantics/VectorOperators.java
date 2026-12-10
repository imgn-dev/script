package be.imgn.script.internal.semantics;

import be.imgn.script.internal.syntax.BinaryOperator;
import be.imgn.script.internal.syntax.SourceSpan;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// Resolves the operators the language defines on the built-in structs (milestone 4 design 6.1): `+`, `-`, `*` and
/// `/` on two vectors of one size, component by component; `*` of a vector and an `f32` on either side and `/` of a
/// vector by an `f32`; unary `-` on a vector or a `quat`. No other operator is defined on them (`%`, `<`, `s / a`),
/// and no script can define one: their operations are [BoundExpression.VectorOperation]s, never calls.
final class VectorOperators {

    private VectorOperators() {}

    /// Returns the operation `left op right` resolves to when it is one of design 6.1's, or `null` when it is not.
    static @Nullable Resolution resolveBinary(BinaryOperator operator, Type left, Type right) {
        if (BuiltinStructs.isVector(left) && left.equals(right)) {
            var componentWise = componentWise(operator);
            return componentWise == null ? null : new Resolution(componentWise, left);
        }
        if (BuiltinStructs.isVector(left) && right == BuiltinType.F32) {
            return switch (operator) {
                case MULTIPLY -> new Resolution(VectorOperator.SCALE, left);
                case DIVIDE -> new Resolution(VectorOperator.DIVIDE_SCALAR, left);
                default -> null;
            };
        }
        if (left == BuiltinType.F32 && BuiltinStructs.isVector(right) && operator == BinaryOperator.MULTIPLY) {
            return new Resolution(VectorOperator.SCALE_LEFT, right);
        }
        return null;
    }

    /// Returns `left op right` as the operation it resolves to, or `null` when it is not one of design 6.1's.
    static BoundExpression.@Nullable VectorOperation bindBinary(
            BinaryOperator operator, BoundExpression left, BoundExpression right, SourceSpan span) {
        var resolution = resolveBinary(operator, left.type(), right.type());
        return resolution == null ? null : resolution.operationOf(left, right, span);
    }

    /// Returns `-operand`, where `operand` is a vector or a `quat`.
    static BoundExpression.VectorOperation bindNegation(BoundExpression operand, SourceSpan span) {
        return new BoundExpression.VectorOperation(VectorOperator.NEGATE, List.of(operand), operand.type(), span);
    }

    /// Returns the text form of `value`, a vector or a `quat`: `vec3(1.0, 2.0, 3.0)`.
    static BoundExpression textFormOf(BoundExpression value) {
        return new BoundExpression.VectorOperation(
                VectorOperator.TEXT_FORM, List.of(value), BuiltinType.STRING, value.span());
    }

    private static @Nullable VectorOperator componentWise(BinaryOperator operator) {
        return switch (operator) {
            case ADD -> VectorOperator.ADD;
            case SUBTRACT -> VectorOperator.SUBTRACT;
            case MULTIPLY -> VectorOperator.MULTIPLY;
            case DIVIDE -> VectorOperator.DIVIDE;
            default -> null;
        };
    }

    /// The operation a binary operator resolves to on the built-in structs, and the type of its result.
    record Resolution(VectorOperator operator, Type resultType) {

        /// Returns the operation on `left` and `right`.
        BoundExpression.VectorOperation operationOf(BoundExpression left, BoundExpression right, SourceSpan span) {
            return new BoundExpression.VectorOperation(operator, List.of(left, right), resultType, span);
        }
    }
}
