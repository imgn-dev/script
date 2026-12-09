package be.imgn.script.internal.semantics;

import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.syntax.Expression;
import java.util.ArrayList;
import java.util.List;

/// Binds the calls of the conversion forms of `i32` and `f32` (milestone 3 design 4.5): a result form's argument
/// must be directly a Java call or field read of the form's Java type (E0255), and an argument form's an `i32`.
/// Where an argument form may be used is checked where its value goes: only a Java argument or field accepts it
/// (E0250 elsewhere, from [BindingContext#requireValue(BoundExpression)]).
final class JavaConversionFormBinder {

    private final BindingContext context;
    private final ExpressionBinder expressions;

    JavaConversionFormBinder(BindingContext context, ExpressionBinder expressions) {
        this.context = context;
        this.expressions = expressions;
    }

    /// Binds `call`, a call of `form`.
    BoundExpression bind(JavaConversionForm form, Expression.CallExpression call) {
        var arguments = new ArrayList<BoundExpression>();
        for (var argument : call.arguments()) {
            // A result form's argument is a Java value, which is not a script value.
            arguments.add(form.isResultForm() ? expressions.bind(argument) : expressions.bindValue(argument));
        }
        if (arguments.size() != 1) {
            expressions.reportArgumentCount(form.qualifiedName(), 1, arguments.size(), call.span());
            return new BoundExpression.ErrorExpression(call.span());
        }
        var argument = arguments.getFirst();
        var checked = form.isResultForm()
                ? requireJavaResult(form, argument)
                : context.requireType(argument, form.parameterType());
        return checked.type().isError()
                ? new BoundExpression.ErrorExpression(call.span())
                : new BoundExpression.BuiltinCall(form.function(), List.of(checked), call.span());
    }

    /// Returns `argument`, the argument of the result form `form`, or an erroneous expression after reporting that
    /// it is not a Java call or field read of the form's Java type (E0255). An erroneous argument passes silently.
    private BoundExpression requireJavaResult(JavaConversionForm form, BoundExpression argument) {
        var isJavaResult =
                argument instanceof BoundExpression.JavaCall || argument instanceof BoundExpression.JavaFieldRead;
        if (argument.type().isError() || (isJavaResult && argument.type().equals(form.javaType()))) {
            return argument;
        }
        context.report(
                DiagnosticCode.RESULT_FORM_MISUSED,
                argument.span(),
                form.qualifiedName(),
                form.javaType().displayName());
        return new BoundExpression.ErrorExpression(argument.span());
    }
}
