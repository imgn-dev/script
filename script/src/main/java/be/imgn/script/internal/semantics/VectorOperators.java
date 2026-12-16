package be.imgn.script.internal.semantics;

import be.imgn.script.internal.syntax.BinaryOperator;
import be.imgn.script.internal.syntax.SourceSpan;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// Resolves the operators and methods the language defines on the built-in structs (milestone 4 design 6.1): `+`,
/// `-`, `*` and `/` on two vectors of one size, component by component; `*` of a vector and an `f32` on either side
/// and `/` of a vector by an `f32`; unary `-` on a vector or a `quat`; `*` on two `quat`, their Hamilton product;
/// the methods `dot` to `slerp`, and `quat.fromAxisAngle`. No other operator is defined on them (`%`, `<`, `s / a`),
/// and no script can define one: their operations are [BoundExpression.VectorOperation]s, never calls.
final class VectorOperators {

    /// The name of the one member of a built-in struct named through its type: `quat.fromAxisAngle(axis, angle)`.
    static final String FROM_AXIS_ANGLE = "fromAxisAngle";

    private static final Type VEC3 = new StructType(BuiltinStructs.VEC3);
    private static final Type QUAT = new StructType(BuiltinStructs.QUAT);

    /// The names of the methods of the built-in structs, of one or another of them.
    private static final List<String> METHOD_NAMES = List.of(
            "conjugate",
            "cross",
            "distance",
            "dot",
            "length",
            "lengthSquared",
            "lerp",
            "normalized",
            "rotate",
            "slerp");

    private VectorOperators() {}

    /// Returns the operation `left op right` resolves to when it is one of design 6.1's, or `null` when it is not.
    static @Nullable Resolution resolveBinary(BinaryOperator operator, Type left, Type right) {
        return left.equals(right) ? resolveSameTypes(operator, left) : resolveScaling(operator, left, right);
    }

    /// Returns the operation `left op right` resolves to on two operands of type `type`: a component-wise operation
    /// of two vectors, or the Hamilton product of two `quat`.
    private static @Nullable Resolution resolveSameTypes(BinaryOperator operator, Type type) {
        if (type.equals(QUAT)) {
            return operator == BinaryOperator.MULTIPLY ? new Resolution(VectorOperator.QUAT_MULTIPLY, QUAT) : null;
        }
        var componentWise = BuiltinStructs.isVector(type) ? componentWise(operator) : null;
        return componentWise == null ? null : new Resolution(componentWise, type);
    }

    /// Returns the operation `left op right` resolves to on a vector and an `f32`: a scaling.
    private static @Nullable Resolution resolveScaling(BinaryOperator operator, Type left, Type right) {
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

    /// Returns the method `name` of values of type `receiverType`, or `null` when it is not a built-in struct or has
    /// no such method.
    static @Nullable VectorMethod method(Type receiverType, String name) {
        if (!BuiltinStructs.isBuiltin(receiverType)) {
            return null;
        }
        return receiverType.equals(QUAT) ? quatMethod(name) : vectorMethod(receiverType, name);
    }

    /// Returns `quat.fromAxisAngle`, the one member of a built-in struct named through its type.
    static VectorMethod fromAxisAngle() {
        return new VectorMethod(VectorOperator.FROM_AXIS_ANGLE, List.of(VEC3, BuiltinType.F32), QUAT);
    }

    /// Returns the names of the methods of values of type `receiverType`, sorted, or none if it is not a built-in
    /// struct.
    static List<String> methodNamesOf(Type receiverType) {
        return METHOD_NAMES.stream()
                .filter(name -> method(receiverType, name) != null)
                .toList();
    }

    private static @Nullable VectorMethod vectorMethod(Type vector, String name) {
        return switch (name) {
            case "dot" -> new VectorMethod(VectorOperator.DOT, List.of(vector), BuiltinType.F32);
            case "cross" ->
                vector.equals(VEC3) ? new VectorMethod(VectorOperator.CROSS, List.of(vector), vector) : null;
            case "lengthSquared" -> new VectorMethod(VectorOperator.LENGTH_SQUARED, List.of(), BuiltinType.F32);
            case "length" -> new VectorMethod(VectorOperator.LENGTH, List.of(), BuiltinType.F32);
            case "normalized" -> new VectorMethod(VectorOperator.NORMALIZED, List.of(), vector);
            case "distance" -> new VectorMethod(VectorOperator.DISTANCE, List.of(vector), BuiltinType.F32);
            case "lerp" -> new VectorMethod(VectorOperator.LERP, List.of(vector, BuiltinType.F32), vector);
            default -> null;
        };
    }

    private static @Nullable VectorMethod quatMethod(String name) {
        return switch (name) {
            case "normalized" -> new VectorMethod(VectorOperator.NORMALIZED, List.of(), QUAT);
            case "conjugate" -> new VectorMethod(VectorOperator.CONJUGATE, List.of(), QUAT);
            case "rotate" -> new VectorMethod(VectorOperator.ROTATE, List.of(VEC3), VEC3);
            case "slerp" -> new VectorMethod(VectorOperator.SLERP, List.of(QUAT, BuiltinType.F32), QUAT);
            default -> null;
        };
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

    /// A method of the built-in structs (design 6.1): the operation it binds to, the types of its arguments after
    /// the receiver (all of them for `quat.fromAxisAngle`, which has none), and the type of its result.
    record VectorMethod(VectorOperator operator, List<Type> parameterTypes, Type resultType) {

        VectorMethod {
            parameterTypes = List.copyOf(parameterTypes);
        }

        /// Returns the call of this method on `operands`, the receiver first if there is one, then the arguments.
        BoundExpression.VectorOperation operationOf(List<BoundExpression> operands, SourceSpan span) {
            return new BoundExpression.VectorOperation(operator, operands, resultType, span);
        }
    }
}
