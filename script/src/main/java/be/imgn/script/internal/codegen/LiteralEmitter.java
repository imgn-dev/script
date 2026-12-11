package be.imgn.script.internal.codegen;

import be.imgn.script.internal.compiler.LinkageRequest;
import be.imgn.script.internal.semantics.BoundExpression;

/// Emits literals: each pushes one constant, a function constant through the unit's linkage.
final class LiteralEmitter {

    private LiteralEmitter() {}

    static void emit(EmissionContext context, BoundExpression.Literal literal) {
        switch (literal) {
            case BoundExpression.IntegerLiteral integer -> emitInteger(context, integer);
            case BoundExpression.FloatLiteral floatingPoint -> emitFloat(context, floatingPoint);
            case BoundExpression.BooleanLiteral bool -> emitBoolean(context, bool);
            case BoundExpression.StringLiteral string -> emitString(context, string);
            case BoundExpression.NullLiteral _ -> context.code().aconst_null();
            case BoundExpression.FunctionConstant constant -> emitFunctionConstant(context, constant);
        }
    }

    /// Pushes the immortal value of a function of the module: a linkage constant of the installation (milestone
    /// 6 design 2.2).
    private static void emitFunctionConstant(EmissionContext context, BoundExpression.FunctionConstant constant) {
        var function = constant.function();
        var request = new LinkageRequest.FunctionConstant(
                function.name(),
                FunctionEmitter.methodNameOf(function),
                context.descriptors().of(function));
        RuntimeReferences.loadFunctionConstant(context, request);
    }

    private static void emitInteger(EmissionContext context, BoundExpression.IntegerLiteral literal) {
        context.code().loadConstant(literal.value());
    }

    private static void emitFloat(EmissionContext context, BoundExpression.FloatLiteral literal) {
        // loadConstant picks fconst_0 only for positive zero, so -0.0 keeps its sign.
        context.code().loadConstant(literal.value());
    }

    private static void emitBoolean(EmissionContext context, BoundExpression.BooleanLiteral literal) {
        context.code().loadConstant(literal.value() ? 1 : 0);
    }

    private static void emitString(EmissionContext context, BoundExpression.StringLiteral literal) {
        context.code().loadConstant(literal.value());
    }
}
