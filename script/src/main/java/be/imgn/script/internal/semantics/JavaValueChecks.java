package be.imgn.script.internal.semantics;

import be.imgn.script.internal.diagnostics.DiagnosticCode;

/// Checks the values that go to Java: the arguments of a Java call and the value stored in a Java field (milestone 3
/// design 4.5).
///
/// Besides script values, these positions accept a value of a Java primitive type that is not a script type
/// (`long`, `double`, `short`, `byte`, `char`), when it is directly the result of a Java call or field read, or of
/// an argument form (`i32.toShort(x)`); and they widen a value to the parameter's or field's type when no
/// information can be lost ([OverloadResolver#isWidenedTo(Type, Type)]).
final class JavaValueChecks {

    private final BindingContext context;

    JavaValueChecks(BindingContext context) {
        this.context = context;
    }

    /// Returns `value`, bound for a Java argument or field, or an erroneous expression after reporting that it has
    /// no value (E0213), or that it is of a Java primitive type without being directly a Java call, a Java field
    /// read or an argument form (E0245, E0250).
    BoundExpression requireJavaValue(BoundExpression value) {
        if (value.type() instanceof JavaPrimitiveType && isDirectJavaPrimitive(value)) {
            return value;
        }
        return context.requireValue(value);
    }

    /// Returns `value`, checked by [#requireJavaValue(BoundExpression)], as the value of a parameter or field of
    /// type `expected`: unchanged if it is assignable to it, widened if it widens to it, or an erroneous expression
    /// after reporting that it is neither. A Java call or field read that does not fit is reported as a Java
    /// primitive value to convert (E0245); any other value as a type mismatch (E0210).
    BoundExpression requireAccepted(BoundExpression value, Type expected) {
        var type = value.type();
        if (type.isError() || expected.isError() || Assignability.isAssignable(type, expected)) {
            return value;
        }
        if (OverloadResolver.isWidenedTo(type, expected)) {
            return new BoundExpression.JavaWidening(value, expected, value.span());
        }
        if (type instanceof JavaPrimitiveType && JavaConversionForm.argumentFormOf(value) == null) {
            return context.requireValue(value);
        }
        context.report(DiagnosticCode.TYPE_MISMATCH, value.span(), expected.displayName(), type.displayName());
        return new BoundExpression.ErrorExpression(value.span());
    }

    /// Returns whether `value`, of a Java primitive type, is one of the expressions that may give such a value to
    /// Java: a Java call, a Java field read, or a call of an argument form.
    private static boolean isDirectJavaPrimitive(BoundExpression value) {
        return value instanceof BoundExpression.JavaCall
                || value instanceof BoundExpression.JavaFieldRead
                || JavaConversionForm.argumentFormOf(value) != null;
    }
}
