package be.imgn.script.internal.lowering;

import be.imgn.script.internal.semantics.BoundBlock;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundFieldValue;
import be.imgn.script.internal.semantics.BoundIfArm;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.BuiltinStructs;
import be.imgn.script.internal.semantics.StructType;
import be.imgn.script.internal.semantics.VectorOperator;
import be.imgn.script.internal.syntax.SourceSpan;
import java.util.ArrayList;
import java.util.List;

/// Lowers `q.slerp(r, t)` (milestone 4 design 6.2, 7.9) as design 6.2 defines it, in the operations it is defined
/// by: `d`, the four-component dot product of `q` and `r`; if `d < 0.0`, `r = -r` and `d = -d`; if `d > 0.9995`,
/// `q.lerp(r, t).normalized()`; else, with `θ = math.acos(d)` and `s = math.sin(θ)`, `a = math.sin((1.0 - t) * θ) /
/// s`, `b = math.sin(t * θ) / s`, each component `qc*a + rc*b`.
///
/// The branches are built as bound `if` values over the operands' scalars, each stored first, and taken apart as
/// any `if` of a compound value is ([ResultLocals]); the lerp branch's `normalized()` calls `VectorMath` like any
/// other. A support method would take the registers and nine `float`s, more parameters than the build's rules
/// allow a method (seven).
final class SlerpLowering {

    /// The dot product above which `slerp` interpolates linearly, where the sine of the angle is too small to divide
    /// by.
    private static final float LINEAR_THRESHOLD = 0.9995f;

    private static final float ZERO = 0.0f;

    private static final float ONE = 1.0f;

    /// The components of a `quat`.
    private static final int QUAT_SIZE = 4;

    private static final StructType QUAT = new StructType(BuiltinStructs.QUAT);

    private final ScalarExpansion expansion;

    SlerpLowering(ScalarExpansion expansion) {
        this.expansion = expansion;
    }

    /// Returns `q.slerp(r, t)`, whose operands' scalars, `q`'s, `r`'s and `t`, `operands` holds, taken apart.
    Expansion expand(ScalarOperands operands, SourceSpan span) {
        // Every scalar is read several times, in both branches.
        operands.storeImpureScalars();
        var gathered = operands.toExpansion();
        var scalars = gathered.scalars();
        var q = scalars.subList(0, QUAT_SIZE);
        var r = scalars.subList(QUAT_SIZE, 2 * QUAT_SIZE);
        var t = scalars.getLast();
        var statements = new ArrayList<>(gathered.prelude());
        var f = new F32Operations(statements, span);
        var rawDot = f.stored("dot", VectorFormulas.dot(f, q, r));
        var negatedR = new ArrayList<BoundExpression>();
        for (var component : r) {
            negatedR.add(f.negate(component));
        }
        var near =
                expansion.expand(ifValue(f.less(rawDot, f.literal(ZERO)), quat(negatedR, span), quat(r, span), span));
        statements.addAll(near.prelude());
        var d = f.stored("d", ifValue(f.less(rawDot, f.literal(ZERO)), f.negate(rawDot), rawDot, span));
        var linear = new BoundExpression.VectorOperation(
                VectorOperator.NORMALIZED,
                List.of(new BoundExpression.VectorOperation(
                        VectorOperator.LERP, List.of(quat(q, span), quat(near.scalars(), span), t), QUAT, span)),
                QUAT,
                span);
        var spherical = spherical(q, near.scalars(), t, d, span);
        var result = expansion.expand(ifValue(f.greater(d, f.literal(LINEAR_THRESHOLD)), linear, spherical, span));
        statements.addAll(result.prelude());
        return new Expansion(statements, result.scalars(), true);
    }

    /// The branch of a dot product `d` of at most 0.9995: a block whose value is each component `qc*a + rc*b`, with
    /// `a` and `b` the sine weights of `q` and `r`.
    private static BoundExpression spherical(
            List<BoundExpression> q, List<BoundExpression> r, BoundExpression t, BoundExpression d, SourceSpan span) {
        var statements = new ArrayList<BoundStatement>();
        var f = new F32Operations(statements, span);
        var theta = f.stored("theta", f.acos(d));
        var sine = f.stored("sine", f.sin(theta));
        var a = f.stored("a", f.divide(f.sin(f.multiply(f.subtract(f.literal(ONE), t), theta)), sine));
        var b = f.stored("b", f.divide(f.sin(f.multiply(t, theta)), sine));
        var components = new ArrayList<BoundExpression>();
        for (var index = 0; index < QUAT_SIZE; index++) {
            components.add(f.add(f.multiply(q.get(index), a), f.multiply(r.get(index), b)));
        }
        return new BoundExpression.BlockValue(new BoundBlock(statements, quat(components, span), true, span), QUAT);
    }

    /// Returns `if condition { then } else { otherwise }`, of the type of `then`.
    private static BoundExpression ifValue(
            BoundExpression condition, BoundExpression then, BoundExpression otherwise, SourceSpan span) {
        var arm = new BoundIfArm(condition, new BoundBlock(List.of(), then, true, span));
        return new BoundExpression.IfValue(
                List.of(arm), new BoundBlock(List.of(), otherwise, true, span), then.type(), span);
    }

    /// Returns the `quat` whose components are `components`.
    private static BoundExpression quat(List<BoundExpression> components, SourceSpan span) {
        var values = new ArrayList<BoundFieldValue>();
        var fields = BuiltinStructs.QUAT.fields();
        for (var index = 0; index < QUAT_SIZE; index++) {
            values.add(new BoundFieldValue(fields.get(index), components.get(index)));
        }
        return new BoundExpression.StructConstruction(QUAT, values, span);
    }
}
