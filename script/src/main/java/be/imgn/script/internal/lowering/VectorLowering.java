package be.imgn.script.internal.lowering;

import be.imgn.script.internal.semantics.BoundBinaryOperator;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundUnaryOperator;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.StructType;
import be.imgn.script.internal.semantics.VectorOperator;
import be.imgn.script.internal.syntax.SourceSpan;
import java.util.ArrayList;
import java.util.List;

/// Expands the operations of the built-in structs inline (milestone 4 design 7.9): each becomes `f32` operations on
/// the scalars of its operands, following design 6.2 literally, so that the result has the same bits on every
/// machine. A component of `a + b` is `ac + bc`, of `a * s` is `ac * s`, of `s * a` is `s * ac`, of `a / s` is
/// `ac / s`, of `-a` is `-ac`. The text form becomes an interpolation of the components: `vec3(1.0, 2.0, 3.0)`.
///
/// The operands' scalars are gathered left to right ([ScalarOperands]). An operation that reads them in another
/// order (component by component across two operands), or reads one several times (the `f32` of a scaling), first
/// stores each one that is not pure in a hidden local when one of them has an effect, as an equality does.
final class VectorLowering {

    /// The text between the components of a text form.
    private static final String COMPONENT_SEPARATOR = ", ";

    private final ScalarExpansion expansion;

    VectorLowering(ScalarExpansion expansion) {
        this.expansion = expansion;
    }

    /// Returns `operation`, whose value is a vector or a `quat`, taken apart.
    Expansion expand(BoundExpression.VectorOperation operation) {
        var operands = gather(operation);
        if (!operands.completes()) {
            return operands.toExpansion();
        }
        var reordered = operation.operator() != VectorOperator.NEGATE;
        if (reordered && operands.hasEffectOutside(0, 0)) {
            operands.storeImpureScalars();
        }
        var gathered = operands.toExpansion();
        var components = componentsOf(operation, gathered.scalars());
        return new Expansion(gathered.prelude(), components, true);
    }

    /// Returns `operation`, whose value is a scalar, lowered: the text form of a vector or a `quat`.
    BoundExpression lowerScalar(BoundExpression.VectorOperation operation) {
        if (operation.operator() != VectorOperator.TEXT_FORM) {
            throw new IllegalStateException("not lowered: " + operation);
        }
        var span = operation.span();
        var gathered = gather(operation).toExpansion();
        if (!gathered.completes()) {
            return gathered.neverValue(BuiltinType.STRING, span);
        }
        var operandType = (StructType) operation.operands().getFirst().type();
        var pieces = new ArrayList<String>();
        pieces.add(operandType.symbol().name() + "(");
        for (var index = 1; index < gathered.scalars().size(); index++) {
            pieces.add(COMPONENT_SEPARATOR);
        }
        pieces.add(")");
        return gathered.around(Lowerer.joinedTexts(pieces, gathered.scalars(), span), span);
    }

    /// Returns the scalars of the operands of `operation`, gathered left to right.
    private ScalarOperands gather(BoundExpression.VectorOperation operation) {
        var operands = new ScalarOperands();
        for (var operand : operation.operands()) {
            expansion.addOperand(operands, operand, operand.type());
        }
        return operands;
    }

    /// Returns the components of the result of `operation`, a component-wise operation whose operands' scalars are
    /// `scalars`, in layout order.
    private static List<BoundExpression> componentsOf(
            BoundExpression.VectorOperation operation, List<BoundExpression> scalars) {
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
