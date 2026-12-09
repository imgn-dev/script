package be.imgn.script.internal.codegen;

import be.imgn.script.internal.semantics.BoundBinaryOperator;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundUnaryOperator;

/// Emits `!`, `&&` and `||` (`docs/language/06-expressions.md` 6.4). The binary ones short-circuit: the right
/// operand is evaluated only when the left one does not decide the result.
final class LogicEmitter {

    private final EmissionContext context;
    private final ExpressionEmitter expressions;

    LogicEmitter(EmissionContext context, ExpressionEmitter expressions) {
        this.context = context;
        this.expressions = expressions;
    }

    static boolean handles(BoundUnaryOperator operator) {
        return operator == BoundUnaryOperator.BOOL_NOT;
    }

    void emitNot(BoundExpression.Unary not) {
        expressions.emit(not.operand());
        // A bool is 0 or 1 on the stack; xor with 1 flips it.
        context.code().iconst_1().ixor();
    }

    void emitShortCircuit(BoundExpression.Binary binary) {
        if (binary.operator() == BoundBinaryOperator.BOOL_AND) {
            emitAnd(binary);
        } else {
            emitOr(binary);
        }
    }

    /// `left && right`: if left is false, the result is false without evaluating right; otherwise it is right.
    private void emitAnd(BoundExpression.Binary and) {
        var code = context.code();
        var leftIsFalse = code.newLabel();
        var end = code.newLabel();
        expressions.emit(and.left());
        code.ifeq(leftIsFalse);
        expressions.emit(and.right());
        code.goto_(end);
        code.labelBinding(leftIsFalse);
        code.iconst_0();
        code.labelBinding(end);
    }

    /// `left || right`: if left is true, the result is true without evaluating right; otherwise it is right.
    private void emitOr(BoundExpression.Binary or) {
        var code = context.code();
        var leftIsTrue = code.newLabel();
        var end = code.newLabel();
        expressions.emit(or.left());
        code.ifne(leftIsTrue);
        expressions.emit(or.right());
        code.goto_(end);
        code.labelBinding(leftIsTrue);
        code.iconst_1();
        code.labelBinding(end);
    }
}
