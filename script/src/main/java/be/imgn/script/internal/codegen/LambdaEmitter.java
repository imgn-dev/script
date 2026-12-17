package be.imgn.script.internal.codegen;

import be.imgn.script.internal.compiler.CanonicalSyntax;
import be.imgn.script.internal.compiler.LinkageRequest;
import be.imgn.script.internal.layout.ScalarKind;
import be.imgn.script.internal.runtime.CompilerRuntime;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.LambdaSymbol;

/// Emits what concerns lambdas (milestone 6 design 2.1, 2.2): the immortal value of one that captures nothing, a
/// new value of the slot of one that captures, and the reads of captures in the prologue of a lambda's method.
final class LambdaEmitter {

    private LambdaEmitter() {}

    /// Pushes the immortal value of `lambda`, which captures nothing: a linkage constant, of the installation of
    /// the module whose source contains it, which a constant another module exports may hold (milestone 6
    /// design 1.2 rule 5).
    static void emitConstant(EmissionContext context, LambdaSymbol lambda) {
        var request = new LinkageRequest.LambdaConstant(
                CanonicalSyntax.identityOf(lambda.module(), lambda),
                lambda.methodName(),
                context.descriptors().ofValueCall(lambda.type()));
        RuntimeReferences.loadLambdaConstant(context, request);
    }

    /// Pushes a new value of the slot of the lambda `value` creates, whose captures the code that follows
    /// writes: `newValue()` on the slot, a linkage constant; or, for a scoped value, `pushScoped` of the slot
    /// on the pin stack, which takes the arena's next object (design F11 rule 2).
    private static void emitNewValue(EmissionContext context, BoundExpression.NewFunctionValue value) {
        var lambda = value.lambda();
        var request = new LinkageRequest.FunctionSlotEntry(
                CanonicalSyntax.identityOf(context.moduleName(), lambda),
                lambda.methodName(),
                context.descriptors().ofValueCall(lambda.type()),
                value.captures());
        context.markLine(value.span());
        if (value.scoped()) {
            RuntimeReferences.loadPinStack(context);
            RuntimeReferences.loadFunctionSlot(context, request);
            // Stack: pin stack, function slot.
            RuntimeReferences.invokeVirtual(context.code(), CompilerRuntime.PIN_STACK_PUSH_SCOPED);
        } else {
            RuntimeReferences.loadFunctionSlot(context, request);
            // A metered compile calls the metered twin, which charges the value's bytes (milestone 8 design AL2).
            RuntimeReferences.invokeRuntime(context, CompilerRuntime.FUNCTION_SLOT_NEW_VALUE);
        }
    }

    /// Returns the accessor of `FunctionValue` that reads a capture of the kind `kind`.
    static CompilerRuntime.RuntimeMember accessorOf(ScalarKind kind) {
        return switch (kind) {
            case INT -> CompilerRuntime.FUNCTION_VALUE_INT_CAPTURE;
            case FLOAT -> CompilerRuntime.FUNCTION_VALUE_FLOAT_CAPTURE;
            case LONG -> CompilerRuntime.FUNCTION_VALUE_LONG_CAPTURE;
            case REFERENCE -> CompilerRuntime.FUNCTION_VALUE_REFERENCE_CAPTURE;
        };
    }

    /// Emits `lowered`, a node of lambdas that lowering creates: a new value or a capture read.
    static void emit(EmissionContext context, ExpressionEmitter expressions, BoundExpression.Lowered lowered) {
        switch (lowered) {
            case BoundExpression.NewFunctionValue value -> emitNewValue(context, value);
            case BoundExpression.CaptureRead read -> emitCaptureRead(context, expressions, read);
            default -> throw new IllegalArgumentException("not a node of lambdas: " + lowered);
        }
    }

    /// Pushes the capture `read` reads, once `expressions` pushed the function value: its kind's accessor, then a
    /// cast to its class for a reference.
    private static void emitCaptureRead(
            EmissionContext context, ExpressionEmitter expressions, BoundExpression.CaptureRead read) {
        expressions.emit(read.value());
        var code = context.code();
        code.loadConstant(read.capture());
        RuntimeReferences.invokeVirtual(code, accessorOf(read.kind()));
        if (read.kind() == ScalarKind.REFERENCE) {
            code.checkcast(JvmTypes.descriptorOf(read.type()));
        }
    }
}
