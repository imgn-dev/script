package be.imgn.script.internal.semantics;

import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.syntax.BinaryOperator;
import be.imgn.script.internal.syntax.Expression;
import be.imgn.script.internal.syntax.FieldInitializer;
import be.imgn.script.internal.syntax.SourceSpan;
import be.imgn.script.internal.syntax.TypeSyntax;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// Binds what expressions do with struct values (milestone 4 design 1.2–1.4): constructions, field reads and
/// equality. The places a field assignment stores into are resolved by [AssignmentBinder].
final class StructBinder {

    private final BindingContext context;
    private final ExpressionBinder expressions;

    StructBinder(BindingContext context, ExpressionBinder expressions) {
        this.context = context;
        this.expressions = expressions;
    }

    /// Binds `Path { field: value, ... }`. Every initialiser is bound, in written order, even when the path names
    /// no struct, so that its own errors are reported.
    BoundExpression bindConstruction(Expression.ConstructionExpression construction) {
        var type = resolveConstructedType(construction.path());
        var values = new ArrayList<BoundExpression>();
        for (var initializer : construction.initializers()) {
            values.add(expressions.bindValue(valueOf(initializer)));
        }
        if (type == null) {
            return new BoundExpression.ErrorExpression(construction.span());
        }
        var fieldValues = bindFieldValues(type, construction, values);
        return fieldValues == null
                ? new BoundExpression.ErrorExpression(construction.span())
                : new BoundExpression.StructConstruction(type, fieldValues, construction.span());
    }

    /// Returns the expression an initialiser gives its field: its value, or the variable of the field's name for the
    /// shorthand.
    private static Expression valueOf(FieldInitializer initializer) {
        var value = initializer.value();
        return value == null ? new Expression.NameExpression(initializer.name(), initializer.nameSpan()) : value;
    }

    /// Returns the struct type `path` names, or `null` after reporting that it names none. A type with an error
    /// gives `null` silently.
    private @Nullable StructType resolveConstructedType(Expression path) {
        if (!(path instanceof Expression.NameExpression name)) {
            context.report(DiagnosticCode.UNKNOWN_TYPE, path.span(), ExpressionBinder.pathText(path));
            return null;
        }
        var type = context.resolveType(TypeSyntax.Named.of(name.name(), name.span()));
        if (type instanceof StructType structType) {
            return structType;
        }
        if (type instanceof JavaClassType) {
            var hint = "it is a Java class; write 'new " + name.name() + "(...)'";
            context.report(DiagnosticCode.NOT_CONSTRUCTIBLE, name.span(), name.name(), hint);
        } else if (!type.isError()) {
            context.report(DiagnosticCode.NOT_CONSTRUCTIBLE, name.span(), name.name(), "it is not a struct");
        }
        return null;
    }

    /// Returns the values of the fields of a construction of `type`: the initialisers in written order, each checked
    /// against its field's type, then the defaults of the omitted fields in declaration order. Returns `null` after
    /// reporting an unknown field (E0230), a field given twice (E0261) or a missing one (E0260); a value or default
    /// with an error gives `null` silently.
    private @Nullable List<BoundFieldValue> bindFieldValues(
            StructType type, Expression.ConstructionExpression construction, List<BoundExpression> values) {
        var initializers = construction.initializers();
        var fieldValues = new ArrayList<BoundFieldValue>();
        var given = new HashSet<String>();
        var valid = true;
        var allFieldsKnown = true;
        for (var index = 0; index < initializers.size(); index++) {
            var initializer = initializers.get(index);
            var field = type.symbol().field(initializer.name());
            if (field == null) {
                context.report(
                        DiagnosticCode.MEMBER_NOT_FOUND,
                        initializer.nameSpan(),
                        type.displayName(),
                        initializer.name());
                allFieldsKnown = false;
            } else if (!given.add(field.name())) {
                context.report(DiagnosticCode.FIELD_GIVEN_TWICE, initializer.nameSpan(), initializer.name());
                valid = false;
            } else {
                var value = context.requireType(values.get(index), field.type());
                valid &= !value.type().isError();
                fieldValues.add(new BoundFieldValue(field, value));
            }
        }
        // A misspelt field would also be reported as missing: one mistake, one diagnostic.
        if (!allFieldsKnown || !appendDefaults(type, construction.path().span(), given, fieldValues)) {
            return null;
        }
        return valid ? fieldValues : null;
    }

    /// Appends the defaults of the fields of `type` not `given`, in declaration order; returns whether every such
    /// field has a default without an error, after reporting the first that has none (E0260).
    ///
    /// A default not bound yet is met only by a construction in a top-level constant's initialiser, which is bound
    /// before the defaults and which a construction keeps from folding: its value stands in as an erroneous
    /// expression, which nothing reads.
    private boolean appendDefaults(
            StructType type, SourceSpan pathSpan, Set<String> given, List<BoundFieldValue> fieldValues) {
        var complete = true;
        var missingReported = false;
        for (var field : type.symbol().fields()) {
            if (given.contains(field.name())) {
                continue;
            }
            var defaultValue = field.defaultValue();
            if (!field.hasDefault()) {
                if (!missingReported) {
                    context.report(DiagnosticCode.MISSING_FIELD_VALUE, pathSpan, type.displayName(), field.name());
                    missingReported = true;
                }
                complete = false;
            } else if (defaultValue != null) {
                fieldValues.add(new BoundFieldValue(field, defaultValue));
            } else if (field.defaultBound()) {
                complete = false;
            } else {
                fieldValues.add(new BoundFieldValue(field, new BoundExpression.ErrorExpression(field.span())));
            }
        }
        return complete;
    }

    /// Binds `receiver.name` where `receiver` is a struct value: the read of its field.
    BoundExpression bindFieldRead(BoundExpression receiver, StructType type, Expression.MemberAccess access) {
        var field = resolveField(type, access);
        return field == null
                ? new BoundExpression.ErrorExpression(access.span())
                : new BoundExpression.FieldRead(receiver, field, access.span());
    }

    /// Returns the field of `type` that `access` names, or `null` after reporting that it has none (E0230).
    @Nullable
    FieldSymbol resolveField(StructType type, Expression.MemberAccess access) {
        var field = type.symbol().field(access.name());
        if (field == null) {
            context.report(DiagnosticCode.MEMBER_NOT_FOUND, access.nameSpan(), type.displayName(), access.name());
        }
        return field;
    }

    /// Reports the call `receiver.name(...)` where `receiver` is a struct value, which has no methods: a field's
    /// value cannot be called (E0208), and any other name is not a member (E0230).
    void reportMethodCall(StructType type, Expression.MemberAccess access) {
        var field = resolveField(type, access);
        if (field != null) {
            context.report(
                    DiagnosticCode.NOT_CALLABLE, access.span(), field.type().displayName());
        }
    }

    /// Binds `left op right` where an operand is a struct value: `==` and `!=` on two values of one struct type
    /// compare them field by field (design 1.3); any other operator, or operand types, is reported (E0202).
    BoundExpression bindOperation(Expression.BinaryExpression binary, BoundExpression left, BoundExpression right) {
        var operator = binary.operator();
        var isEquality = operator == BinaryOperator.EQUAL || operator == BinaryOperator.NOT_EQUAL;
        if (isEquality && left.type().equals(right.type())) {
            var negated = operator == BinaryOperator.NOT_EQUAL;
            return new BoundExpression.CompoundEquality(left, right, negated, binary.span());
        }
        context.report(
                DiagnosticCode.BINARY_OPERATOR_TYPE_MISMATCH,
                binary.span(),
                operator.text(),
                left.type().displayName(),
                right.type().displayName());
        return new BoundExpression.ErrorExpression(binary.span());
    }
}
