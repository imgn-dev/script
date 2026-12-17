package be.imgn.script.internal.codegen;

import be.imgn.script.internal.runtime.CompilerRuntime;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BuiltinType;

/// Emits calls of the built-in `print`: the value's text form goes to the VM's print sink
/// (`docs/language/14-standard-library.md` 14.1).
final class PrintEmitter {

    private final EmissionContext context;
    private final ExpressionEmitter expressions;

    PrintEmitter(EmissionContext context, ExpressionEmitter expressions) {
        this.context = context;
        this.expressions = expressions;
    }

    void emitPrint(BoundExpression.Print print) {
        var code = context.code();
        // Stack: services.
        RuntimeReferences.loadVmServices(context);
        // Stack: services, value.
        expressions.emit(print.argument());
        // Stack: services, text.
        emitConversionToText(print.argument());
        // The argument may span lines or contain a trapping operation on a later line; the call itself belongs to the
        // line of `print`.
        context.markLine(print.span());
        RuntimeReferences.invokeVirtual(code, CompilerRuntime.VM_SERVICES_PRINT);
    }

    /// Replaces the value on top of the stack by its canonical text form (`docs/language/06-expressions.md` 6.10).
    private void emitConversionToText(BoundExpression value) {
        var type = value.type();
        if (type == BuiltinType.I32) {
            RuntimeReferences.invokeStatic(context.code(), CompilerRuntime.TEXT_FORM_OF_I32);
        } else if (type == BuiltinType.I64) {
            RuntimeReferences.invokeStatic(context.code(), CompilerRuntime.TEXT_FORM_OF_I64);
        } else if (type == BuiltinType.F32) {
            RuntimeReferences.invokeStatic(context.code(), CompilerRuntime.TEXT_FORM_OF_F32);
        } else if (type == BuiltinType.BOOL) {
            RuntimeReferences.invokeStatic(context.code(), CompilerRuntime.TEXT_FORM_OF_BOOL);
        } else if (type != BuiltinType.STRING) {
            throw new IllegalStateException("the checker let an unprintable type through: " + type.displayName());
        }
    }
}
