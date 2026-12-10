package be.imgn.script.internal.lowering;

import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.runtime.CompilerRuntime;
import be.imgn.script.internal.semantics.BoundBinaryOperator;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundUnaryOperator;
import be.imgn.script.internal.semantics.BuiltinFunction;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.StructType;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.semantics.VectorOperator;
import be.imgn.script.internal.syntax.SourceSpan;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/// Lowers the operations of the built-in structs (milestone 4 design 7.9): each becomes `f32` operations on the
/// scalars of its operands, following design 6.2 literally, so that the result has the same bits on every machine.
/// A component of `a + b` is `ac + bc`, of `a * s` is `ac * s`, of `s * a` is `s * ac`, of `a / s` is `ac / s`, of
/// `-a` is `-ac`; the geometric operations are [VectorFormulas]; `slerp` is [SlerpLowering]. `normalized()`, which
/// branches, calls `VectorMath` with the registers first and reads the registers after, like a script function. The
/// text form becomes an interpolation of the components: `vec3(1.0, 2.0, 3.0)`.
///
/// The operands' scalars are gathered left to right ([ScalarOperands]). An operation that reads them in another
/// order (component by component across two operands), or reads one several times (the `f32` of a scaling, the
/// components of a dot product), first stores each one that is not pure in a hidden local when one of them has an
/// effect, as an equality does.
final class VectorLowering {

    /// The text between the components of a text form.
    private static final String COMPONENT_SEPARATOR = ", ";

    /// The smallest number of components of a built-in struct, that of `vec2`.
    private static final int SMALLEST_SIZE = 2;

    /// The components of a `vec3`.
    private static final int VEC3_SIZE = 3;

    /// The components of a `quat`.
    private static final int QUAT_SIZE = 4;

    /// `VectorMath`'s `normalized` for 2, 3 and 4 components.
    private static final List<CompilerRuntime.RuntimeMember> NORMALIZED_BY_SIZE = List.of(
            CompilerRuntime.VECTOR_MATH_NORMALIZED_2,
            CompilerRuntime.VECTOR_MATH_NORMALIZED_3,
            CompilerRuntime.VECTOR_MATH_NORMALIZED_4);

    private final ScalarExpansion expansion;
    private final Layouts layouts;
    private final SlerpLowering slerp;

    VectorLowering(ScalarExpansion expansion, Layouts layouts) {
        this.expansion = expansion;
        this.layouts = layouts;
        this.slerp = new SlerpLowering(expansion);
    }

    /// Returns `operation`, whose value is a vector or a `quat`, taken apart.
    Expansion expand(BoundExpression.VectorOperation operation) {
        var operands = gather(operation);
        if (!operands.completes()) {
            return operands.toExpansion();
        }
        return switch (operation.operator()) {
            case NORMALIZED -> normalized(operation, operands.toExpansion());
            case SLERP -> slerp.expand(operands, operation.span());
            default -> inline(operation, operands);
        };
    }

    /// Returns `operation`, whose value is a scalar, lowered: the text form of a vector or a `quat`, or an `f32`
    /// (`dot`, `lengthSquared`, `length`, `distance`).
    BoundExpression lowerScalar(BoundExpression.VectorOperation operation) {
        var span = operation.span();
        var operands = gather(operation);
        if (!operands.completes()) {
            return operands.toExpansion().neverValue(operation.type(), span);
        }
        if (operation.operator() == VectorOperator.TEXT_FORM) {
            return textForm(operation, operands.toExpansion());
        }
        if (operands.hasEffectOutside(0, 0)) {
            operands.storeImpureScalars();
        }
        var gathered = operands.toExpansion();
        var statements = new ArrayList<>(gathered.prelude());
        var f = new F32Operations(statements, span);
        var value = scalarOf(operation, f, gathered.scalars());
        return new Expansion(statements, List.of(value), true).scalarValue(BuiltinType.F32, span);
    }

    /// Returns the scalars of the operands of `operation`, gathered left to right.
    private ScalarOperands gather(BoundExpression.VectorOperation operation) {
        var operands = new ScalarOperands();
        for (var operand : operation.operands()) {
            expansion.addOperand(operands, operand, operand.type());
        }
        return operands;
    }

    /// Returns the text form of the vector or `quat` whose scalars `gathered` holds, which complete normally.
    private static BoundExpression textForm(BoundExpression.VectorOperation operation, Expansion gathered) {
        var operandType = (StructType) operation.operands().getFirst().type();
        var pieces = new ArrayList<String>();
        pieces.add(operandType.symbol().name() + "(");
        for (var index = 1; index < gathered.scalars().size(); index++) {
            pieces.add(COMPONENT_SEPARATOR);
        }
        pieces.add(")");
        var span = operation.span();
        return gathered.around(Lowerer.joinedTexts(pieces, gathered.scalars(), span), span);
    }

    /// Returns `operation`, expanded inline, whose operands' scalars `operands` holds.
    private static Expansion inline(BoundExpression.VectorOperation operation, ScalarOperands operands) {
        var operator = operation.operator();
        var readsOnceInOrder = operator == VectorOperator.NEGATE || operator == VectorOperator.CONJUGATE;
        if (!readsOnceInOrder && operands.hasEffectOutside(0, 0)) {
            operands.storeImpureScalars();
        }
        var gathered = operands.toExpansion();
        var statements = new ArrayList<>(gathered.prelude());
        var f = new F32Operations(statements, operation.span());
        var components = componentsOf(operation, f, gathered.scalars());
        return new Expansion(statements, components, true);
    }

    /// Returns `a.normalized()`, where `gathered` holds the scalars of `a`: the call of `VectorMath`'s method for its
    /// size, whose result comes back as a script function's does.
    private Expansion normalized(BoundExpression.VectorOperation operation, Expansion gathered) {
        var scalars = gathered.scalars();
        var member = NORMALIZED_BY_SIZE.get(scalars.size() - SMALLEST_SIZE);
        var function = new BuiltinFunction(
                member.name(),
                null,
                Collections.<Type>nCopies(scalars.size(), BuiltinType.F32),
                BuiltinType.F32,
                false,
                new BuiltinFunction.CompoundHelper(member));
        var call = new BoundExpression.BuiltinCall(function, scalars, operation.span());
        return RegisterTransfers.callResult(gathered.prelude(), call, layouts.layoutOf(operation.type()));
    }

    /// Returns the value of `operation`, an `f32`, whose operands' scalars are `scalars`.
    private static BoundExpression scalarOf(
            BoundExpression.VectorOperation operation, F32Operations f, List<BoundExpression> scalars) {
        var half = scalars.size() / 2;
        return switch (operation.operator()) {
            case DOT -> VectorFormulas.dot(f, scalars.subList(0, half), scalars.subList(half, scalars.size()));
            case LENGTH_SQUARED -> VectorFormulas.lengthSquared(f, scalars);
            case LENGTH -> VectorFormulas.length(f, scalars);
            case DISTANCE ->
                VectorFormulas.distance(f, scalars.subList(0, half), scalars.subList(half, scalars.size()));
            default -> throw new IllegalStateException("not lowered: " + operation);
        };
    }

    /// Returns the components of the result of `operation`, an operation whose operands' scalars are `scalars`, in
    /// layout order.
    private static List<BoundExpression> componentsOf(
            BoundExpression.VectorOperation operation, F32Operations f, List<BoundExpression> scalars) {
        var span = operation.span();
        return switch (operation.operator()) {
            case ADD -> pairwise(BoundBinaryOperator.F32_ADD, scalars, span);
            case SUBTRACT -> pairwise(BoundBinaryOperator.F32_SUBTRACT, scalars, span);
            case MULTIPLY -> pairwise(BoundBinaryOperator.F32_MULTIPLY, scalars, span);
            case DIVIDE -> pairwise(BoundBinaryOperator.F32_DIVIDE, scalars, span);
            case SCALE -> scaled(BoundBinaryOperator.F32_MULTIPLY, scalars, span);
            case DIVIDE_SCALAR -> scaled(BoundBinaryOperator.F32_DIVIDE, scalars, span);
            case SCALE_LEFT -> scaledLeft(scalars, span);
            case NEGATE -> negated(scalars, span);
            default -> geometricComponents(operation, f, scalars);
        };
    }

    /// Returns the components of the result of `operation`, a geometric operation of design 6.2 whose result is a
    /// vector or a `quat` and whose operands' scalars are `scalars`.
    private static List<BoundExpression> geometricComponents(
            BoundExpression.VectorOperation operation, F32Operations f, List<BoundExpression> scalars) {
        var size = scalars.size();
        return switch (operation.operator()) {
            case CROSS -> VectorFormulas.cross(f, scalars.subList(0, VEC3_SIZE), scalars.subList(VEC3_SIZE, size));
            case LERP -> {
                var half = (size - 1) / 2;
                yield VectorFormulas.lerp(
                        f, scalars.subList(0, half), scalars.subList(half, size - 1), scalars.getLast());
            }
            case FROM_AXIS_ANGLE -> VectorFormulas.fromAxisAngle(f, scalars.subList(0, VEC3_SIZE), scalars.getLast());
            case QUAT_MULTIPLY ->
                VectorFormulas.hamiltonProduct(f, scalars.subList(0, QUAT_SIZE), scalars.subList(QUAT_SIZE, size));
            case CONJUGATE -> VectorFormulas.conjugate(f, scalars);
            case ROTATE -> VectorFormulas.rotate(f, scalars.subList(0, QUAT_SIZE), scalars.subList(QUAT_SIZE, size));
            default -> throw new IllegalStateException("not lowered: " + operation);
        };
    }

    /// `a op b` component by component: `scalars` holds the components of `a`, then those of `b`.
    private static List<BoundExpression> pairwise(
            BoundBinaryOperator operator, List<BoundExpression> scalars, SourceSpan span) {
        var size = scalars.size() / 2;
        var components = new ArrayList<BoundExpression>();
        for (var index = 0; index < size; index++) {
            components.add(f32(operator, scalars.get(index), scalars.get(size + index), span));
        }
        return components;
    }

    /// `a op s`, each component of `a` by `s`: `scalars` holds the components of `a`, then `s`.
    private static List<BoundExpression> scaled(
            BoundBinaryOperator operator, List<BoundExpression> scalars, SourceSpan span) {
        var factor = scalars.getLast();
        var components = new ArrayList<BoundExpression>();
        for (var component : scalars.subList(0, scalars.size() - 1)) {
            components.add(f32(operator, component, factor, span));
        }
        return components;
    }

    /// `s * a`, `s` times each component of `a`: `scalars` holds `s`, then the components of `a`.
    private static List<BoundExpression> scaledLeft(List<BoundExpression> scalars, SourceSpan span) {
        var factor = scalars.getFirst();
        var components = new ArrayList<BoundExpression>();
        for (var component : scalars.subList(1, scalars.size())) {
            components.add(f32(BoundBinaryOperator.F32_MULTIPLY, factor, component, span));
        }
        return components;
    }

    /// `-a`, each component negated.
    private static List<BoundExpression> negated(List<BoundExpression> scalars, SourceSpan span) {
        var components = new ArrayList<BoundExpression>();
        for (var component : scalars) {
            components.add(
                    new BoundExpression.Unary(BoundUnaryOperator.F32_NEGATE, component, BuiltinType.F32, span, span));
        }
        return components;
    }

    private static BoundExpression f32(
            BoundBinaryOperator operator, BoundExpression left, BoundExpression right, SourceSpan span) {
        return new BoundExpression.Binary(operator, left, right, BuiltinType.F32, span, span);
    }
}
