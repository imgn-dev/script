package be.imgn.script.internal.lowering;

import be.imgn.script.internal.semantics.BoundBinaryOperator;
import be.imgn.script.internal.semantics.BoundBlock;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundIfArm;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.syntax.SourceSpan;
import java.util.ArrayList;
import java.util.List;

/// The rewrites that keep code from following an expression that cannot complete normally (design 4), so that the
/// emitter never emits dead code, which the Class-File API, keeping dead code, rejects when it computes the stack
/// maps (`ModuleClassEmitter`).
///
/// They hold an invariant of the lowered tree: an expression that cannot complete normally is a block or an `if`
/// whose conditions all complete, never an operation, a call or a conversion of one, so [#completes] needs to look
/// only at the top of a lowered expression.
final class Completion {

    private Completion() {}

    /// Returns whether a lowered expression can complete normally.
    static boolean completes(BoundExpression lowered) {
        return switch (lowered) {
            case BoundExpression.BlockValue block -> block.block().completesNormally();
            case BoundExpression.IfValue ifValue -> ifValueCompletes(ifValue);
            default -> true;
        };
    }

    private static boolean ifValueCompletes(BoundExpression.IfValue ifValue) {
        for (var arm : ifValue.arms()) {
            if (arm.block().completesNormally()) {
                return true;
            }
        }
        return ifValue.elseBlock().completesNormally();
    }

    /// Returns whether running the lowered `statements` in order can reach their end: nothing follows a lowered
    /// statement that cannot complete normally, so only the last one decides.
    static boolean endsNormally(List<BoundStatement> statements) {
        return statements.isEmpty() || statements.getLast().completesNormally();
    }

    /// Returns `operation`, made of the lowered `operands` evaluated in order, or a [#sequence] of the operands when
    /// one of them cannot complete normally: the operation itself is then never reached.
    static BoundExpression orNever(BoundExpression operation, List<BoundExpression> operands) {
        for (var operand : operands) {
            if (!completes(operand)) {
                return sequence(operands, operation.type(), operation.span());
            }
        }
        return operation;
    }

    /// Returns a block of type `type` that evaluates `operands` in order, up to the first that cannot complete
    /// normally, and never completes. One of the lowered `operands` must not complete normally: otherwise the
    /// block, marked as one that never completes, would complete.
    ///
    /// @throws IllegalStateException if every operand can complete normally
    static BoundExpression sequence(List<BoundExpression> operands, Type type, SourceSpan span) {
        var statements = new ArrayList<BoundStatement>();
        for (var operand : operands) {
            statements.add(asStatement(operand, operand.span()));
            if (!completes(operand)) {
                return new BoundExpression.BlockValue(new BoundBlock(statements, null, false, span), type);
            }
        }
        throw new IllegalStateException("a sequence needs an operand that cannot complete normally");
    }

    /// Returns a statement that evaluates the lowered `expression` and discards its value. One that cannot complete
    /// normally, a block or an `if`, becomes the statement form of itself, which leaves no value.
    static BoundStatement asStatement(BoundExpression expression, SourceSpan span) {
        if (completes(expression)) {
            return new BoundStatement.ExpressionStatement(expression, span);
        }
        return switch (expression) {
            case BoundExpression.BlockValue block -> new BoundStatement.BlockStatement(block.block());
            case BoundExpression.IfValue ifValue ->
                new BoundStatement.If(ifValue.arms(), ifValue.elseBlock(), false, ifValue.span());
            default -> throw new IllegalStateException("not lowered: " + expression);
        };
    }

    /// Returns the index of the first of the lowered `arms` whose condition cannot complete normally, or -1. A
    /// condition, `if let` included, completes when its head does.
    static int firstConditionThatCannotComplete(List<BoundIfArm> arms) {
        for (var index = 0; index < arms.size(); index++) {
            if (!completes(arms.get(index).condition().head())) {
                return index;
            }
        }
        return -1;
    }

    /// Returns the `else` block that replaces `arm` and the arms after it, when its condition cannot complete
    /// normally: the condition's head is evaluated when no earlier arm is taken, and nothing after it runs.
    static BoundBlock conditionAsElse(BoundIfArm arm) {
        var condition = arm.condition().head();
        return new BoundBlock(List.of(asStatement(condition, condition.span())), null, false, condition.span());
    }

    /// Returns `left && right` or `left || right` from its lowered operands. When `left` cannot complete normally,
    /// neither can the operation; when `right` cannot, the operation becomes the `if` it stands for,
    /// `if left { right } else { false }` or `if left { true } else { right }`.
    static BoundExpression shortCircuit(BoundExpression.Binary binary, BoundExpression left, BoundExpression right) {
        var span = binary.span();
        if (!completes(left)) {
            return sequence(List.of(left), BuiltinType.BOOL, span);
        }
        if (completes(right)) {
            return new BoundExpression.Binary(
                    binary.operator(), left, right, binary.type(), binary.operatorSpan(), span);
        }
        var isAnd = binary.operator() == BoundBinaryOperator.BOOL_AND;
        var rightBlock = new BoundBlock(List.of(asStatement(right, right.span())), null, false, right.span());
        var decided = new BoundBlock(List.of(), new BoundExpression.BooleanLiteral(!isAnd, span), true, span);
        return isAnd
                ? new BoundExpression.IfValue(
                        List.of(new BoundIfArm(left, rightBlock)), decided, BuiltinType.BOOL, span)
                : new BoundExpression.IfValue(
                        List.of(new BoundIfArm(left, decided)), rightBlock, BuiltinType.BOOL, span);
    }
}
