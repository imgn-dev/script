package be.imgn.script.internal.codegen;

import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundUnaryOperator;

/// Emits `!`, `&&` and `||` (`docs/language/06-expressions.md` 6.4), and the eager `&` that lowering produces.
/// `&&` and `||` short-circuit: the right operand is evaluated only when the left one does not decide the result.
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

    /// Emits `&&`, `||`, or the eager `&` that lowering produces.
    void emitBinary(BoundExpression.Binary binary) {
        switch (binary.operator()) {
            case BOOL_AND -> emitAnd(binary);
            case BOOL_OR -> emitOr(binary);
            case BOOL_EAGER_AND -> emitEagerAnd(binary);
            default -> throw new IllegalArgumentException("not a logical operator: " + binary.operator());
        }
    }

    /// `left & right`, both always evaluated (milestone 4 design 1.3): a compound equality has no branches.
    private void emitEagerAnd(BoundExpression.Binary and) {
        // Stack: left, right -> 1 if both are 1, else 0.
        expressions.emit(and.left());
        expressions.emit(and.right());
        context.code().iand();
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
