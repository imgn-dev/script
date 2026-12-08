package be.imgn.script.internal.codegen;

import be.imgn.script.internal.semantics.BoundExpression;

/// Emits literals: each pushes one constant.
final class LiteralEmitter {

    private LiteralEmitter() {}

    static void emitInteger(EmissionContext context, BoundExpression.IntegerLiteral literal) {
        context.code().loadConstant(literal.value());
    }

    static void emitFloat(EmissionContext context, BoundExpression.FloatLiteral literal) {
        // loadConstant picks fconst_0 only for positive zero, so -0.0 keeps its sign.
        context.code().loadConstant(literal.value());
    }

    static void emitBoolean(EmissionContext context, BoundExpression.BooleanLiteral literal) {
        context.code().loadConstant(literal.value() ? 1 : 0);
    }

    static void emitString(EmissionContext context, BoundExpression.StringLiteral literal) {
        context.code().loadConstant(literal.value());
    }
}
