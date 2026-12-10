package be.imgn.script.internal.semantics;

import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.syntax.Expression;
import be.imgn.script.internal.syntax.TypeSyntax;
import be.imgn.script.internal.syntax.VariantForm;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// Binds the constructions of the variants of sum types (milestone 4 design 2.2), always qualified by their sum type:
/// `Outcome.Hit { damage: 12, critical: false }` (with design 1.2's rules, without defaults), `Outcome.Heal(5)`
/// (one argument per field) and `Outcome.Miss`.
///
/// A variant written in another form than its own is reported (E0278), as is a name that is no variant (E0230). A
/// construction of a variant of an erroneous sum type is erroneous silently; its values are still bound, so that
/// their own errors are reported.
final class VariantBinder {

    private final BindingContext context;
    private final ExpressionBinder expressions;

    VariantBinder(BindingContext context, ExpressionBinder expressions) {
        this.context = context;
        this.expressions = expressions;
    }

    /// Returns the sum type that `receiver`, the receiver of a member access, names, or `null` if it names none.
    @Nullable
    SumTypeSymbol sumTypeNamedBy(Expression receiver) {
        if (ExpressionBinder.withoutParentheses(receiver) instanceof Expression.NameExpression name
                && context.scope().lookup(name.name()) instanceof SumTypeSymbol sum) {
            return sum;
        }
        return null;
    }

    /// Binds `Sum.Variant`, a unit variant.
    BoundExpression bindUnit(SumTypeSymbol sum, Expression.MemberAccess access) {
        var variant = resolveVariant(sum, access, VariantForm.UNIT);
        return variant == null
                ? new BoundExpression.ErrorExpression(access.span())
                : new BoundExpression.VariantConstruction(sum.type(), variant.tag(), List.of(), access.span());
    }

    /// Binds `Sum.Variant(arguments)`, a variant with positional fields: one argument per field, each assignable to
    /// its field's type (E0204 for another count).
    BoundExpression bindPositional(SumTypeSymbol sum, Expression.MemberAccess access, Expression.CallExpression call) {
        var variant = resolveVariant(sum, access, VariantForm.POSITIONAL);
        var arguments = new ArrayList<BoundExpression>();
        for (var argument : call.arguments()) {
            arguments.add(expressions.bindValue(argument));
        }
        if (variant == null) {
            return new BoundExpression.ErrorExpression(call.span());
        }
        var fieldTypes = new ArrayList<Type>();
        for (var field : variant.fields()) {
            fieldTypes.add(field.type());
        }
        var checked = expressions.checkArguments(qualifiedName(sum, variant), fieldTypes, arguments, call.span());
        if (checked == null) {
            return new BoundExpression.ErrorExpression(call.span());
        }
        var values = new ArrayList<BoundFieldValue>();
        for (var index = 0; index < checked.size(); index++) {
            var value = checked.get(index);
            if (value.type().isError()) {
                return new BoundExpression.ErrorExpression(call.span());
            }
            values.add(new BoundFieldValue(variant.fields().get(index), value));
        }
        return new BoundExpression.VariantConstruction(sum.type(), variant.tag(), values, call.span());
    }

    /// Binds `Sum.Variant { field: value, ... }`, a variant with named fields, whose path is `access`.
    BoundExpression bindConstruction(
            SumTypeSymbol sum, Expression.MemberAccess access, Expression.ConstructionExpression construction) {
        var variant = resolveVariant(sum, access, VariantForm.NAMED);
        var values = expressions.structs().bindInitializers(construction);
        if (variant == null) {
            return new BoundExpression.ErrorExpression(construction.span());
        }
        var fieldValues = expressions
                .structs()
                .bindFieldValues(qualifiedName(sum, variant), variant.fields(), construction, values);
        return fieldValues == null
                ? new BoundExpression.ErrorExpression(construction.span())
                : new BoundExpression.VariantConstruction(sum.type(), variant.tag(), fieldValues, construction.span());
    }

    /// Returns the variant of `sum` that `access` names, written in the form `form`, or `null` after reporting that
    /// it names none (E0230) or that the variant has another form (E0278). A variant of an erroneous sum type gives
    /// `null` silently.
    private @Nullable VariantSymbol resolveVariant(
            SumTypeSymbol sum, Expression.MemberAccess access, VariantForm form) {
        if (isErroneous(sum, access)) {
            return null;
        }
        var variant = sum.variant(access.name());
        if (variant == null) {
            context.report(DiagnosticCode.MEMBER_NOT_FOUND, access.nameSpan(), sum.name(), access.name());
            return null;
        }
        if (variant.form() != form) {
            var path = ExpressionBinder.pathText(ExpressionBinder.withoutParentheses(access.receiver()))
                    + "."
                    + access.name();
            context.report(
                    DiagnosticCode.WRONG_CONSTRUCTOR_FORM,
                    access.span(),
                    "variant '" + variant.name() + "' has " + fieldsDescription(variant.form()),
                    path + writtenForm(variant.form()));
            return null;
        }
        return variant;
    }

    /// Returns whether `sum` is erroneous: its name, as `access` writes it, resolves to the error type.
    private boolean isErroneous(SumTypeSymbol sum, Expression.MemberAccess access) {
        var type = context.resolveType(
                TypeSyntax.Named.of(sum.name(), access.receiver().span()));
        return !type.equals(sum.type());
    }

    /// Returns how E0278 describes the fields of a variant of form `form`: `named fields`.
    private static String fieldsDescription(VariantForm form) {
        return switch (form) {
            case NAMED -> "named fields";
            case POSITIONAL -> "positional fields";
            case UNIT -> "no fields";
        };
    }

    /// Returns what E0278 asks to write after a variant's path for its form `form`: ` { ... }`, `(...)` or nothing.
    private static String writtenForm(VariantForm form) {
        return switch (form) {
            case NAMED -> " { ... }";
            case POSITIONAL -> "(...)";
            case UNIT -> "";
        };
    }

    /// Returns how diagnostics name a variant: `Outcome.Hit`.
    private static String qualifiedName(SumTypeSymbol sum, VariantSymbol variant) {
        return sum.name() + "." + variant.name();
    }
}
