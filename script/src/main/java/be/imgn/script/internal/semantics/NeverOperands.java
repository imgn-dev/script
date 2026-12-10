package be.imgn.script.internal.semantics;

import be.imgn.script.internal.syntax.SourceSpan;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// Operations on a value of type `never` (milestone 4 design 3.5). Such a value never exists, so an operator, a
/// conversion, a member access, `print`, an interpolation or a construction applied to it never runs: it is not
/// checked, as an operand of the error type is not, and is bound as the evaluation of its operands up to that
/// value.
final class NeverOperands {

    private NeverOperands() {}

    /// Returns whether `expression` has the type `never`.
    static boolean isNever(BoundExpression expression) {
        return expression.type() == NeverType.NEVER;
    }

    /// Returns what an operation on `operand` alone, written at `span`, binds to when it is not checked, or `null`:
    /// an erroneous expression when the operand has an error, and the operand itself when it has the type `never`.
    static @Nullable BoundExpression unchecked(BoundExpression operand, SourceSpan span) {
        if (operand.type().isError()) {
            return new BoundExpression.ErrorExpression(span);
        }
        return isNever(operand) ? operand : null;
    }

    /// Returns an expression of type `never` that evaluates `operands` in order up to the first of type `never`, or
    /// `null` if none has that type. An operand before it is evaluated for its effects, unless it is a literal or a
    /// read of a local, which have none.
    static @Nullable BoundExpression firstNever(List<BoundExpression> operands, SourceSpan span) {
        for (var index = 0; index < operands.size(); index++) {
            var operand = operands.get(index);
            if (isNever(operand)) {
                return index == 0 ? operand : sequence(operands.subList(0, index), operand, span);
            }
        }
        return null;
    }

    /// Returns what a construction whose field values are `values`, in evaluation order, binds to when one of them
    /// has the type `never`, or `null` if none has: as [#firstNever], so that no construction of a type holding a
    /// value that never exists, such as `Option<never>`, is ever bound.
    static @Nullable BoundExpression firstNeverField(List<BoundFieldValue> values, SourceSpan span) {
        var operands = new ArrayList<BoundExpression>();
        for (var value : values) {
            operands.add(value.value());
        }
        return firstNever(operands, span);
    }

    private static BoundExpression sequence(List<BoundExpression> before, BoundExpression never, SourceSpan span) {
        var statements = new ArrayList<BoundStatement>();
        for (var operand : before) {
            if (!(operand instanceof BoundExpression.Literal) && !(operand instanceof BoundExpression.LocalRead)) {
                statements.add(new BoundStatement.ExpressionStatement(operand, operand.span()));
            }
        }
        if (statements.isEmpty()) {
            return never;
        }
        return new BoundExpression.BlockValue(new BoundBlock(statements, never, false, span), NeverType.NEVER);
    }
}
