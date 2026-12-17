package be.imgn.script.internal.codegen;

import be.imgn.script.internal.compiler.LinkageRequest;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.FunctionSymbol;
import be.imgn.script.internal.semantics.LambdaSymbol;
import be.imgn.script.internal.vm.Signature.ScriptFunctionSignature;

/// Emits literals: each pushes one constant, a function constant through the unit's linkage.
final class LiteralEmitter {

    private LiteralEmitter() {}

    static void emit(EmissionContext context, BoundExpression.Literal literal) {
        switch (literal) {
            case BoundExpression.IntegerLiteral integer -> emitInteger(context, integer);
            case BoundExpression.FloatLiteral floatingPoint -> emitFloat(context, floatingPoint);
            case BoundExpression.LongLiteral integer -> context.code().loadConstant(integer.value());
            case BoundExpression.BooleanLiteral bool -> emitBoolean(context, bool);
            case BoundExpression.StringLiteral string -> emitString(context, string);
            case BoundExpression.NullLiteral _ -> context.code().aconst_null();
            case BoundExpression.FunctionConstant constant -> emitFunctionConstant(context, constant);
        }
    }

    /// Pushes the immortal value of a named function, or of a lambda that captures nothing: a linkage constant,
    /// of the installation of the module that declares it (milestone 6 design 2.2, 6.6), or for a function
    /// another module published, the VM's value of its path, which follows a replacement (design 1.4).
    private static void emitFunctionConstant(EmissionContext context, BoundExpression.FunctionConstant constant) {
        if (!(constant.function() instanceof FunctionSymbol function)) {
            LambdaEmitter.emitConstant(context, (LambdaSymbol) constant.function());
            return;
        }
        var path = function.globalPath();
        if (path != null) {
            var signature = new ScriptFunctionSignature(function.parameterTypes(), function.returnType());
            RuntimeReferences.loadPathValue(
                    context,
                    new LinkageRequest.GlobalFunctionValue(
                            path, signature, context.descriptors().of(function)));
            return;
        }
        var module = function.module();
        var request = new LinkageRequest.FunctionConstant(
                module == null ? context.moduleName() : module,
                function.name(),
                FunctionEmitter.methodNameOf(function),
                context.descriptors().of(function),
                function.exported());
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
