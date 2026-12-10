package be.imgn.script.internal.codegen;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.internal.semantics.BoundBinaryOperator;
import be.imgn.script.internal.semantics.BoundBlock;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.LocalVariable;
import be.imgn.script.internal.semantics.LocalVariable.LocalKind;
import be.imgn.script.internal.syntax.SourceSpan;
import java.util.List;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/// The weighing of [CodeSizeEstimate] on hand-built lowered trees.
class CodeSizeEstimateTest {

    private static final SourceSpan SPAN = SourceSpan.emptyAt(0);

    private static final LocalVariable X = new LocalVariable("x", BuiltinType.I32, LocalKind.LET, SPAN);

    private static final LocalVariable Y = new LocalVariable("y", BuiltinType.I32, LocalKind.VAR, SPAN);

    /// Lowering may use one node in several places, which the emitter emits each time: a read of `x` that is the
    /// operand of an exact parent, an addition, and of a generic one, a comparison, weighs as two reads would.
    @Test
    void aSharedOperandCountsOncePerPlaceItIsEmitted() {
        var shared = new BoundExpression.LocalRead(X, SPAN);

        var withShared = estimateOf(() -> shared);
        var withCopies = estimateOf(() -> new BoundExpression.LocalRead(X, SPAN));

        assertThat(withShared).isEqualTo(withCopies);
    }

    /// Returns the estimate of `y = x + 1; x < 1; x < 1; y = x + 1;`, each read of `x` given by `read`.
    private static CodeSizeEstimate estimateOf(Supplier<BoundExpression> read) {
        var assignment = new BoundStatement.Assignment(Y, binary(BoundBinaryOperator.I32_ADD, read.get()), SPAN);
        var comparison = new BoundStatement.ExpressionStatement(binary(BoundBinaryOperator.I32_LESS, read.get()), SPAN);
        var statements = List.<BoundStatement>of(assignment, comparison, comparison, assignment);
        return CodeSizeEstimate.of(new BoundStatement.BlockStatement(new BoundBlock(statements, null, true, SPAN)));
    }

    private static BoundExpression binary(BoundBinaryOperator operator, BoundExpression left) {
        var type = operator == BoundBinaryOperator.I32_LESS ? BuiltinType.BOOL : BuiltinType.I32;
        return new BoundExpression.Binary(
                operator, left, new BoundExpression.IntegerLiteral(1, SPAN), type, SPAN, SPAN);
    }
}
