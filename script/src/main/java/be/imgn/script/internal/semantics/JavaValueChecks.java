package be.imgn.script.internal.semantics;

import be.imgn.script.internal.diagnostics.DiagnosticCode;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// Checks the values that go to Java: the arguments of a Java call and the value stored in a Java field (milestone 3
/// design 4.5).
///
/// Besides script values, these positions accept a value of a Java primitive type that is not a script type
/// (`long`, `double`, `short`, `byte`, `char`), when it is directly the result of a Java call or field read, or of
/// an argument form (`i32.toShort(x)`); and they widen a value to the parameter's or field's type when no
/// information can be lost ([OverloadResolver#isWidenedTo(Type, Type)]), and a struct to `Some` of it where the
/// type of a record that may be `null` expects an `Option` (milestone 4 design 8.2).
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
    /// type `expected`: unchanged if it is assignable to it, widened if it widens to it, wrapped in `Some` if it is
    /// the struct of an `Option` it expects ([#isWrappedInSome]), converted to the host functional interface it
    /// expects if it is a function value ([#toCallback]), or an erroneous expression after reporting that it is
    /// none of them. A Java call or field read that does not fit is reported as a Java primitive value to convert
    /// (E0245); any other value as a type mismatch (E0210).
    BoundExpression requireAccepted(BoundExpression value, Type expected) {
        var type = value.type();
        if (type.isError() || expected.isError() || Assignability.isAssignable(type, expected)) {
            return value;
        }
        var converted = convertedTo(value, expected);
        if (converted == null && type instanceof FunctionType function) {
            converted = toCallback(value, function, expected);
        }
        if (converted != null) {
            return converted;
        }
        if (type instanceof JavaPrimitiveType && JavaConversionForm.argumentFormOf(value) == null) {
            return context.requireValue(value);
        }
        context.report(DiagnosticCode.TYPE_MISMATCH, value.span(), expected.displayName(), type.displayName());
        return new BoundExpression.ErrorExpression(value.span());
    }

    /// Returns `value`, a function value of type `function`, converted to the host functional interface `expected`
    /// names, nullable or not (milestone 6 design 5.1), or an erroneous expression after reporting that the
    /// interface cannot be implemented (E0292) or that the function is not of its mapped type (E0210); `null` if
    /// `expected` names no declared interface.
    @Nullable
    BoundExpression toCallback(BoundExpression value, FunctionType function, Type expected) {
        var target = CallbackInterfaces.interfaceOf(expected);
        if (target == null) {
            return null;
        }
        return switch (CallbackInterfaces.mappingOf(target.declaredClass(), context.javaClasses())) {
            case null -> null;
            case CallbackInterfaces.Mapping.Refused(var reason) -> {
                context.report(
                        DiagnosticCode.NOT_A_CALLBACK_INTERFACE,
                        value.span(),
                        function.displayName(),
                        target.displayName(),
                        reason);
                yield new BoundExpression.ErrorExpression(value.span());
            }
            case CallbackInterfaces.Mapping.Mapped(var _, var mapped)
            when mapped.equals(function) -> new BoundExpression.JavaCallback(value, target, value.span());
            case CallbackInterfaces.Mapping.Mapped(var _, var mapped) -> {
                context.report(
                        DiagnosticCode.TYPE_MISMATCH, value.span(), mapped.displayName(), function.displayName());
                yield new BoundExpression.ErrorExpression(value.span());
            }
        };
    }

    /// Returns `value` converted to `expected` by an implicit widening or by the boundary conversion to `Some`, or
    /// `null` if neither applies.
    private static @Nullable BoundExpression convertedTo(BoundExpression value, Type expected) {
        var type = value.type();
        if (OverloadResolver.isWidenedTo(type, expected)) {
            return new BoundExpression.JavaWidening(value, expected, value.span());
        }
        if (expected instanceof OptionType option && isWrappedInSome(type, option)) {
            var field =
                    BuiltinVariants.fieldsOf(option, BuiltinVariants.SOME_TAG).getFirst();
            return new BoundExpression.VariantConstruction(
                    option, BuiltinVariants.SOME_TAG, List.of(new BoundFieldValue(field, value)), value.span());
        }
        return null;
    }

    /// Returns whether a value of type `type` goes to a Java parameter or field of type `expected` by the boundary
    /// conversion of a struct `S` to `Some(S)` (milestone 4 design 8.2): `expected` is an `Option`, the type of a
    /// record that may be `null`, and the value is of its struct.
    static boolean isWrappedInSome(Type type, Type expected) {
        return expected instanceof OptionType(var valueType) && Assignability.isAssignable(type, valueType);
    }

    /// Returns whether `value`, of a Java primitive type, is one of the expressions that may give such a value to
    /// Java: a Java call, a Java field read, or a call of an argument form.
    private static boolean isDirectJavaPrimitive(BoundExpression value) {
        return value instanceof BoundExpression.JavaCall
                || value instanceof BoundExpression.JavaFieldRead
                || JavaConversionForm.argumentFormOf(value) != null;
    }
}
