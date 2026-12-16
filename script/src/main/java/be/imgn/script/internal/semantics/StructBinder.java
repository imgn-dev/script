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

/// Binds what expressions do with struct values (milestone 4 design 1.2–1.5): constructions, field reads, method
/// calls, text forms and equality; and the method calls, text forms and equality of sum type values (design 2.3),
/// whose constructions [VariantBinder] binds. The places a field assignment stores into are resolved by
/// [AssignmentBinder].
final class StructBinder {

    private final BindingContext context;
    private final ExpressionBinder expressions;

    StructBinder(BindingContext context, ExpressionBinder expressions) {
        this.context = context;
        this.expressions = expressions;
    }

    /// Binds `Path { field: value, ... }`: the construction of a struct, or of a variant of a sum type with named
    /// fields (`Outcome.Hit { ... }`, which [VariantBinder] binds). Every initialiser is bound, in written order,
    /// even when the path names no struct, so that its own errors are reported.
    BoundExpression bindConstruction(Expression.ConstructionExpression construction) {
        if (construction.path() instanceof Expression.MemberAccess access) {
            var sum = expressions.variants().sumTypeNamedBy(access.receiver());
            if (sum != null) {
                return expressions.variants().bindConstruction(sum, access, construction);
            }
        }
        var type = resolveConstructedType(construction.path());
        var values = bindInitializers(
                construction, type == null ? List.of() : type.symbol().fields());
        if (type == null) {
            return new BoundExpression.ErrorExpression(construction.span());
        }
        var fieldValues = bindFieldValues(
                type.displayName(),
                new FieldOwner(type.symbol(), null),
                type.symbol().fields(),
                construction,
                values);
        return fieldValues == null
                ? new BoundExpression.ErrorExpression(construction.span())
                : structConstruction(type, fieldValues, construction.span());
    }

    /// Binds `vec3(x, y, z)`, the call form that only the built-in structs have (design 6.1): the construction of
    /// `struct` whose arguments are the values of its fields in declaration order. Its arguments are checked as a
    /// function's are (E0204, E0210).
    BoundExpression bindCallConstruction(StructSymbol struct, Expression.CallExpression call) {
        var fields = struct.fields();
        var fieldTypes = new ArrayList<Type>();
        for (var field : fields) {
            fieldTypes.add(field.type());
        }
        var arguments = expressions.bindArgumentValues(call.arguments(), fieldTypes);
        var checked = expressions.checkArguments(struct.name(), fieldTypes, arguments, call.span());
        if (checked == null) {
            return new BoundExpression.ErrorExpression(call.span());
        }
        var values = new ArrayList<BoundFieldValue>();
        var valid = true;
        for (var index = 0; index < fields.size(); index++) {
            var value = checked.get(index);
            valid &= !value.type().isError();
            values.add(new BoundFieldValue(fields.get(index), value));
        }
        return valid
                ? structConstruction(new StructType(struct), values, call.span())
                : new BoundExpression.ErrorExpression(call.span());
    }

    /// Returns the construction of `type` whose field values are `values`, or, if one of them has the type `never`,
    /// the evaluation of the values up to it, of that type: the construction never completes (design 3.5).
    private BoundExpression structConstruction(StructType type, List<BoundFieldValue> values, SourceSpan span) {
        var never = NeverOperands.firstNeverField(values, span);
        return never == null ? new BoundExpression.StructConstruction(type, values, span) : never;
    }

    /// Binds the initialisers of `construction`, in written order, each where a value of the type of its field among
    /// `fields` is expected (design 3.4), if it names one.
    List<BoundExpression> bindInitializers(Expression.ConstructionExpression construction, List<FieldSymbol> fields) {
        var values = new ArrayList<BoundExpression>();
        for (var initializer : construction.initializers()) {
            var field = fieldNamed(fields, initializer.name());
            var expected = field == null ? null : field.type();
            values.add(expressions.bindValue(valueOf(initializer), expected));
        }
        return values;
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
        var written = typeWrittenAs(path);
        if (written == null) {
            context.reportUnknown(DiagnosticCode.UNKNOWN_TYPE, path.span(), ExpressionBinder.pathText(path));
            return null;
        }
        var name = new Expression.NameExpression(written.writtenName(), path.span());
        var type = context.resolveType(written);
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

    /// Returns the type `path` names as the path of a construction: a name, or a name through an imported module
    /// (`combat.Damage`, milestone 6 design 6.2); `null` for any other path.
    private static TypeSyntax.@Nullable Named typeWrittenAs(Expression path) {
        return switch (path) {
            case Expression.NameExpression name -> TypeSyntax.Named.of(name.name(), name.span());
            case Expression.MemberAccess(Expression.NameExpression module, var name, var _, var span) ->
                TypeSyntax.Named.qualified(module.name(), name, span);
            default -> null;
        };
    }

    /// Returns the values of the fields of a construction of `typeName`, a struct or a variant of `owner` whose
    /// fields are `fields`: the initialisers in written order, `values` once bound, each checked against the type
    /// of its field, then the defaults of the omitted fields in declaration order. Returns `null` after reporting
    /// an unknown field (E0230), a field given twice (E0261) or a missing one (E0260); a value or default with an
    /// error gives `null` silently.
    @Nullable
    List<BoundFieldValue> bindFieldValues(
            String typeName,
            FieldOwner owner,
            List<FieldSymbol> fields,
            Expression.ConstructionExpression construction,
            List<BoundExpression> values) {
        var initializers = construction.initializers();
        var fieldValues = new ArrayList<BoundFieldValue>();
        var given = new HashSet<String>();
        var valid = true;
        var allFieldsKnown = true;
        for (var index = 0; index < initializers.size(); index++) {
            var initializer = initializers.get(index);
            var field = fieldNamed(fields, initializer.name());
            if (field == null) {
                context.report(DiagnosticCode.MEMBER_NOT_FOUND, initializer.nameSpan(), typeName, initializer.name());
                allFieldsKnown = false;
            } else if (!given.add(field.name())) {
                context.report(DiagnosticCode.FIELD_GIVEN_TWICE, initializer.nameSpan(), initializer.name());
                valid = false;
            } else {
                var value = context.requireType(values.get(index), field.type());
                valid &= !value.type().isError();
                fieldValues.add(new BoundFieldValue(field, value));
                context.recordField(initializer.nameSpan(), field, owner.type(), owner.variant());
            }
        }
        // A misspelt field would also be reported as missing: one mistake, one diagnostic.
        if (!allFieldsKnown
                || !appendDefaults(typeName, fields, construction.path().span(), given, fieldValues)) {
            return null;
        }
        return valid ? fieldValues : null;
    }

    /// Returns the field of `fields` named `name`, or `null` if there is none.
    private static @Nullable FieldSymbol fieldNamed(List<FieldSymbol> fields, String name) {
        for (var field : fields) {
            if (field.name().equals(name)) {
                return field;
            }
        }
        return null;
    }

    /// Appends the defaults of `fields`, the fields of `typeName`, not `given`, in declaration order, each folded
    /// first if it is not yet ([ConstantResolution]); returns whether every such field has a default without an
    /// error, after reporting the first that has none (E0260): a variant's fields have none. A default with an
    /// error, or on a cycle of constants and defaults, gives `false` silently.
    private boolean appendDefaults(
            String typeName,
            List<FieldSymbol> fields,
            SourceSpan pathSpan,
            Set<String> given,
            List<BoundFieldValue> fieldValues) {
        var complete = true;
        var missingReported = false;
        for (var field : fields) {
            if (given.contains(field.name())) {
                continue;
            }
            if (!field.hasDefault()) {
                if (!missingReported) {
                    context.report(DiagnosticCode.MISSING_FIELD_VALUE, pathSpan, typeName, field.name());
                    missingReported = true;
                }
                complete = false;
                continue;
            }
            expressions.constantResolution().resolveDefault(field);
            var defaultValue = field.defaultValue();
            if (defaultValue == null) {
                complete = false;
            } else {
                fieldValues.add(new BoundFieldValue(field, defaultValue));
            }
        }
        return complete;
    }

    /// Binds `receiver.name` where `receiver` is a value of a struct or a sum type `type`: the read of a struct's
    /// field. A method's name without a call is reported (E0207); a sum type has no field (design 2.3), so any
    /// other name is not a member (E0230).
    BoundExpression bindMember(BoundExpression receiver, TypeSymbol type, Expression.MemberAccess access) {
        if (!(type instanceof StructSymbol struct)) {
            if (type.method(access.name()) == null) {
                reportNotAMember(type, access);
            } else {
                context.report(DiagnosticCode.FUNCTION_NOT_CALLED, access.nameSpan(), access.name());
            }
            return new BoundExpression.ErrorExpression(access.span());
        }
        return bindFieldRead(receiver, new StructType(struct), access);
    }

    /// Binds `receiver.name` where `receiver` is a struct value: the read of its field. A method's name without a
    /// call is reported (E0207).
    private BoundExpression bindFieldRead(BoundExpression receiver, StructType type, Expression.MemberAccess access) {
        var isMethod =
                type.symbol().method(access.name()) != null || VectorOperators.method(type, access.name()) != null;
        if (type.symbol().field(access.name()) == null && isMethod) {
            context.report(DiagnosticCode.FUNCTION_NOT_CALLED, access.nameSpan(), access.name());
            return new BoundExpression.ErrorExpression(access.span());
        }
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
            reportNotAMember(type.symbol(), access);
        } else {
            context.recordField(access.nameSpan(), field, type.symbol(), null);
        }
        return field;
    }

    /// Reports that `access`, called, names no method of `type`: a struct's field, whose value cannot be called
    /// (E0208), or nothing (E0230).
    private void reportNotAMethod(TypeSymbol type, Expression.MemberAccess access) {
        if (!(type instanceof StructSymbol struct)) {
            reportNotAMember(type, access);
            return;
        }
        var field = resolveField(new StructType(struct), access);
        if (field != null) {
            context.report(
                    DiagnosticCode.NOT_CALLABLE, access.span(), field.type().displayName());
        }
    }

    /// Reports that `access` names no member of `type` (E0230).
    private void reportNotAMember(TypeSymbol type, Expression.MemberAccess access) {
        context.report(DiagnosticCode.MEMBER_NOT_FOUND, access.nameSpan(), type.name(), access.name());
    }

    /// Binds `receiver.name(arguments)` where `receiver` is a value of a struct or a sum type `type` (design 1.5,
    /// 2.3): the call of its method, with the receiver as `self`, its first argument; on a built-in struct, the
    /// operation its method binds to (design 6.1). A struct field's value cannot be called (E0208), and any other
    /// name is not a member (E0230).
    BoundExpression bindMethodCall(
            BoundExpression receiver,
            TypeSymbol type,
            List<BoundExpression> arguments,
            Expression.MemberAccess access,
            Expression.CallExpression call) {
        return BuiltinStructs.isBuiltin(receiver.type())
                ? bindVectorMethodCall(receiver, type, arguments, access, call)
                : bindDeclaredMethodCall(receiver, type, arguments, access, call);
    }

    /// Binds `receiver.name(arguments)` where `receiver` is a value of the struct or sum type `type`, which a script
    /// declares: the call of its method.
    private BoundExpression bindDeclaredMethodCall(
            BoundExpression receiver,
            TypeSymbol type,
            List<BoundExpression> arguments,
            Expression.MemberAccess access,
            Expression.CallExpression call) {
        var method = type.method(access.name());
        if (method == null) {
            reportNotAMethod(type, access);
            return new BoundExpression.ErrorExpression(call.span());
        }
        context.recordSymbol(access.nameSpan(), method);
        if (!method.signatureKnown()) {
            return new BoundExpression.ErrorExpression(call.span());
        }
        var parameterTypes = method.parameterTypes();
        var checked = expressions.checkArguments(
                method.qualifiedName(), parameterTypes.subList(1, parameterTypes.size()), arguments, call.span());
        if (checked == null) {
            return new BoundExpression.ErrorExpression(call.span());
        }
        checked.addFirst(receiver);
        return new BoundExpression.Call(method, checked, call.span());
    }

    /// Binds `receiver.name(arguments)` where `receiver` is a value of the built-in struct `type`: the operation its
    /// method binds to, with the receiver as its first operand (design 6.1).
    private BoundExpression bindVectorMethodCall(
            BoundExpression receiver,
            TypeSymbol type,
            List<BoundExpression> arguments,
            Expression.MemberAccess access,
            Expression.CallExpression call) {
        var method = VectorOperators.method(receiver.type(), access.name());
        if (method == null) {
            reportNotAMethod(type, access);
            return new BoundExpression.ErrorExpression(call.span());
        }
        context.recordBuiltin(
                access.nameSpan(),
                access.name(),
                new FunctionType(method.parameterTypes(), method.resultType()).displayName());
        var qualifiedName = type.name() + "." + access.name();
        var checked = expressions.checkArguments(qualifiedName, method.parameterTypes(), arguments, call.span());
        if (checked == null) {
            return new BoundExpression.ErrorExpression(call.span());
        }
        checked.addFirst(receiver);
        return method.operationOf(checked, call.span());
    }

    /// Binds `quat.fromAxisAngle(axis, angle)`, whose arguments are `arguments` (design 6.1).
    BoundExpression bindFromAxisAngle(List<BoundExpression> arguments, Expression.CallExpression call) {
        var method = VectorOperators.fromAxisAngle();
        var qualifiedName = BuiltinStructs.QUAT.name() + "." + VectorOperators.FROM_AXIS_ANGLE;
        var checked = expressions.checkArguments(qualifiedName, method.parameterTypes(), arguments, call.span());
        return checked == null
                ? new BoundExpression.ErrorExpression(call.span())
                : method.operationOf(checked, call.span());
    }

    /// Returns the text form of `value`, a value of a struct or a sum type `type`, as `print`, `string(...)` and
    /// interpolation need it (design 1.5): the text form a built-in struct has (design 6.1), the call of its
    /// `toString`, an erroneous expression silently when that method is invalid (E0268 is reported), or `null` when
    /// the type has none.
    @Nullable
    BoundExpression textFormOf(BoundExpression value, TypeSymbol type) {
        if (BuiltinStructs.isBuiltin(value.type())) {
            return VectorOperators.textFormOf(value);
        }
        var method = type.method(TypeDeclarationBinder.TO_STRING);
        if (method == null) {
            return null;
        }
        if (!method.signatureKnown() || !TypeDeclarationBinder.givesTextForm(method)) {
            return new BoundExpression.ErrorExpression(value.span());
        }
        return new BoundExpression.Call(method, List.of(value), value.span());
    }

    /// Binds `left op right` where an operand is a value of a struct, a sum type, an `Option` or a `Result`: `==` and
    /// `!=` on two values of one type compare them field by field (design 1.3, 2.3, 3.7: `()` is always equal to
    /// itself); an operator the language defines on the built-in structs is one of their operations (design 6.1);
    /// any other operator calls the definition one of their types gives it (design 5), and is reported (E0202) when
    /// neither type defines it for these operands. Two collections, or values holding collections, have `==` when
    /// every collection they hold has element types with `==` (milestone 5 design 1.6).
    BoundExpression bindOperation(Expression.BinaryExpression binary, BoundExpression left, BoundExpression right) {
        var operator = binary.operator();
        var isEquality = operator == BinaryOperator.EQUAL || operator == BinaryOperator.NOT_EQUAL;
        if (isEquality && left.type().equals(right.type()) && CollectionForms.hasEquality(left.type())) {
            var negated = operator == BinaryOperator.NOT_EQUAL;
            return new BoundExpression.CompoundEquality(left, right, negated, binary.span());
        }
        var vectorOperation = VectorOperators.bindBinary(operator, left, right, binary.span());
        if (vectorOperation != null) {
            return vectorOperation;
        }
        var operationText =
                context.sourceText(left.span()) + " " + operator.text() + " " + context.sourceText(right.span());
        var call = expressions.operators().resolveBinary(operator, left, right, operationText, binary.span());
        if (call instanceof BoundExpression.OperatorCall defined) {
            context.recordSymbol(binary.operatorSpan(), defined.operator());
        }
        if (call != null) {
            return call;
        }
        context.report(
                DiagnosticCode.BINARY_OPERATOR_TYPE_MISMATCH,
                binary.span(),
                operator.text(),
                left.type().displayName(),
                right.type().displayName());
        return new BoundExpression.ErrorExpression(binary.span());
    }

    /// The type that declares the fields of a construction: a struct, or `variant` of a sum type.
    record FieldOwner(TypeSymbol type, @Nullable VariantSymbol variant) {}
}
