package be.imgn.script.internal.semantics;

import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.syntax.Block;
import be.imgn.script.internal.syntax.Expression;
import be.imgn.script.internal.syntax.SourceSpan;
import be.imgn.script.internal.syntax.TypeSyntax;
import be.imgn.script.internal.syntax.VariantForm;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// Binds the constructions of the variants of sum types (milestone 4 design 2.2), always qualified by their sum type:
/// `Outcome.Hit { damage: 12, critical: false }` (with design 1.2's rules, without defaults), `Outcome.Heal(5)`
/// (one argument per field) and `Outcome.Miss`.
///
/// A variant written in another form than its own is reported (E0278), as is a name that is no variant (E0230). A
/// construction of a variant of an erroneous sum type is erroneous silently; its values are still bound, so that
/// their own errors are reported.
///
/// It also binds the built-in variants `Some`, `None`, `Ok` and `Err`, written without a sum type (design 3.2), whose
/// type comes from the type their position expects (design 3.4).
///
/// A construction one of whose values has the type `never` never completes: it is bound as the evaluation of its
/// values up to that one ([NeverOperands]), so that no type such as `Option<never>` ever reaches a variable.
final class VariantBinder {

    private final BindingContext context;
    private final ExpressionBinder expressions;

    VariantBinder(BindingContext context, ExpressionBinder expressions) {
        this.context = context;
        this.expressions = expressions;
    }

    /// Returns the sum type that `receiver`, the receiver of a member access, names, of the module or of an
    /// imported one (`combat.Outcome`), or `null` if it names none.
    @Nullable
    SumTypeSymbol sumTypeNamedBy(Expression receiver) {
        return context.typeNamedBy(receiver) instanceof SumTypeSymbol sum ? sum : null;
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
        var fieldTypes = new ArrayList<Type>();
        if (variant != null) {
            for (var field : variant.fields()) {
                fieldTypes.add(field.type());
            }
        }
        var arguments = expressions.bindArgumentValues(call.arguments(), fieldTypes);
        if (variant == null) {
            return new BoundExpression.ErrorExpression(call.span());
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
        return variantConstruction(sum.type(), variant.tag(), values, call.span());
    }

    /// Binds `Sum.Variant { field: value, ... }`, a variant with named fields, whose path is `access`.
    BoundExpression bindConstruction(
            SumTypeSymbol sum, Expression.MemberAccess access, Expression.ConstructionExpression construction) {
        var variant = resolveVariant(sum, access, VariantForm.NAMED);
        var values =
                expressions.structs().bindInitializers(construction, variant == null ? List.of() : variant.fields());
        if (variant == null) {
            return new BoundExpression.ErrorExpression(construction.span());
        }
        var fieldValues = expressions
                .structs()
                .bindFieldValues(
                        qualifiedName(sum, variant),
                        new StructBinder.FieldOwner(sum, variant),
                        variant.fields(),
                        construction,
                        values);
        return fieldValues == null
                ? new BoundExpression.ErrorExpression(construction.span())
                : variantConstruction(sum.type(), variant.tag(), fieldValues, construction.span());
    }

    /// Returns the construction of the variant of tag `tag` of `type` whose field values are `values`, or, if one of
    /// them has the type `never`, the evaluation of the values up to it, of that type: the construction never
    /// completes (design 3.5).
    private BoundExpression variantConstruction(Type type, int tag, List<BoundFieldValue> values, SourceSpan span) {
        var never = NeverOperands.firstNeverField(values, span);
        return never == null ? new BoundExpression.VariantConstruction(type, tag, values, span) : never;
    }

    /// Returns whether `name` names a built-in variant: `Some`, `None`, `Ok` or `Err` (design 3.2).
    static boolean isBuiltinVariant(String name) {
        return switch (name) {
            case BuiltinVariants.SOME, BuiltinVariants.NONE, BuiltinVariants.OK, BuiltinVariants.ERR -> true;
            default -> false;
        };
    }

    /// Returns whether `expression`, as written, has a type only where one is expected (design 3.4): `None`,
    /// `Ok(...)` and `Err(...)`; `Some(v)` with such a `v`; and parentheses around such an expression, a
    /// block whose value is one, or an `if` or a `match` each of whose branches or arms has one. It walks the
    /// syntax with an explicit stack rather than by recursion, since it may be asked at every level of a deep
    /// nesting.
    boolean needsExpectedType(Expression expression) {
        var pending = new ArrayDeque<Expression>();
        pending.push(expression);
        while (!pending.isEmpty()) {
            if (!needsOrPushesParts(pending.pop(), pending)) {
                return false;
            }
        }
        return true;
    }

    /// Returns whether the value of `block`, as written, has a type only where one is expected.
    boolean needsExpectedType(Block block) {
        var value = block.trailingExpression();
        return value != null && needsExpectedType(value);
    }

    /// Returns `false` if `expression` has a type of its own; otherwise `true`, after pushing onto `pending` the
    /// parts whose types it takes, if any, which decide whether it needs an expected type.
    private boolean needsOrPushesParts(Expression expression, Deque<Expression> pending) {
        return switch (expression) {
            case Expression.ParenthesizedExpression parenthesized -> pushed(parenthesized.inner(), pending);
            case Expression.NameExpression name ->
                name.name().equals(BuiltinVariants.NONE) && namesBuiltinVariant(name.name());
            case Expression.CallExpression call -> needsOrPushesArgument(call, pending);
            case Expression.BlockExpression block -> pushed(block.block().trailingExpression(), pending);
            case Expression.IfExpression ifExpression -> pushedBranchValues(ifExpression, pending);
            case Expression.MatchExpression match -> pushedArmValues(match, pending);
            case Expression.ListLiteral literal -> pushedElements(literal, pending);
            case Expression.MapLiteral literal -> pushedEntries(literal, pending);
            case Expression.Lambda lambda -> needsParameterTypes(lambda);
            default -> false;
        };
    }

    /// Returns whether `lambda` leaves out the type of a parameter, which only an expected function type gives
    /// (milestone 6 design 1.2 rule 1).
    private static boolean needsParameterTypes(Expression.Lambda lambda) {
        for (var parameter : lambda.parameters()) {
            if (parameter.type() == null) {
                return true;
            }
        }
        return false;
    }

    /// Returns `true` for a list literal, after pushing its elements onto `pending` (milestone 5 design 1.2): `[]`
    /// needs an expected type, and so does a literal whose elements all do.
    private static boolean pushedElements(Expression.ListLiteral literal, Deque<Expression> pending) {
        for (var element : literal.elements()) {
            pending.push(element);
        }
        return true;
    }

    /// Returns `true` for a map literal, after pushing its keys and values onto `pending` (milestone 5 design
    /// 1.2): `[:]` needs an expected type, and so does a literal whose keys and values all do. A literal of
    /// which only the keys, or only the values, all need one is taken to have a type of its own, and is E0262
    /// where it is bound.
    private static boolean pushedEntries(Expression.MapLiteral literal, Deque<Expression> pending) {
        for (var entry : literal.entries()) {
            pending.push(entry.key());
            pending.push(entry.value());
        }
        return true;
    }

    /// Returns `true` for a call of `Ok` or `Err`, and for a call of `Some` with one argument, or of `Array.filled`
    /// or `List.filled` with two (milestone 5 design 1.2), after pushing the argument that gives its type onto
    /// `pending`; `false` for any other call, whose type is its own.
    private boolean needsOrPushesArgument(Expression.CallExpression call, Deque<Expression> pending) {
        if (ExpressionBinder.withoutParentheses(call.callee()) instanceof Expression.MemberAccess access
                && namesFilled(access)) {
            return call.arguments().size() == 2 && pushed(call.arguments().getLast(), pending);
        }
        if (!(ExpressionBinder.withoutParentheses(call.callee()) instanceof Expression.NameExpression name)
                || !namesBuiltinVariant(name.name())) {
            return false;
        }
        return switch (name.name()) {
            case BuiltinVariants.OK, BuiltinVariants.ERR -> true;
            case BuiltinVariants.SOME ->
                call.arguments().size() == 1 && pushed(call.arguments().getFirst(), pending);
            default -> false;
        };
    }

    /// Pushes the value of every branch of `ifExpression` onto `pending`, and returns whether it has an `else` and
    /// every branch a value.
    private static boolean pushedBranchValues(Expression.IfExpression ifExpression, Deque<Expression> pending) {
        var elseBlock = ifExpression.elseBlock();
        if (elseBlock == null) {
            return false;
        }
        for (var arm : ifExpression.arms()) {
            if (!pushed(arm.block().trailingExpression(), pending)) {
                return false;
            }
        }
        return pushed(elseBlock.trailingExpression(), pending);
    }

    /// Pushes the body of every arm of `match` onto `pending`, and returns whether it has an arm.
    private static boolean pushedArmValues(Expression.MatchExpression match, Deque<Expression> pending) {
        for (var arm : match.arms()) {
            pending.push(arm.body());
        }
        return !match.arms().isEmpty();
    }

    /// Pushes `expression` onto `pending` and returns `true`, or returns `false` if there is none.
    private static boolean pushed(@Nullable Expression expression, Deque<Expression> pending) {
        if (expression == null) {
            return false;
        }
        pending.push(expression);
        return true;
    }

    /// Returns whether `name`, where it is used, names the built-in variant of that name: no declaration of the
    /// module or of the global scope hides it.
    /// Returns whether `access` names `Array.filled` or `List.filled`, the types not shadowed.
    private boolean namesFilled(Expression.MemberAccess access) {
        if (!(ExpressionBinder.withoutParentheses(access.receiver()) instanceof Expression.NameExpression name)
                || context.scope().lookup(name.name()) != null) {
            return false;
        }
        var predeclared = PredeclaredNames.lookup(name.name());
        return predeclared != null && CollectionBinder.namesFilled(predeclared, access);
    }

    private boolean namesBuiltinVariant(String name) {
        return isBuiltinVariant(name) && context.scope().lookup(name) == null && !context.isGlobalPath(name);
    }

    /// Binds a built-in variant named without a call: `None`, of the `Option` type expected (design 3.4), which
    /// cannot be inferred without one (E0262); `Some`, `Ok` and `Err` have a positional field (E0278).
    BoundExpression bindBuiltinName(Expression.NameExpression name, @Nullable Type expected) {
        if (!name.name().equals(BuiltinVariants.NONE)) {
            context.report(
                    DiagnosticCode.WRONG_CONSTRUCTOR_FORM,
                    name.span(),
                    "variant '" + name.name() + "' has " + fieldsDescription(VariantForm.POSITIONAL),
                    name.name() + writtenForm(VariantForm.POSITIONAL));
            return new BoundExpression.ErrorExpression(name.span());
        }
        var type = typeFromExpected(name.name(), expected, name.span());
        return type == null
                ? new BoundExpression.ErrorExpression(name.span())
                : new BoundExpression.VariantConstruction(type, BuiltinVariants.NONE_TAG, List.of(), name.span());
    }

    /// Binds a call of a built-in variant (design 3.4, 3.7): `Some(v)` or `Some()`, of the `Option` type expected,
    /// else of `Option<type of v>` or `Option<()>`; `Ok(...)` and `Err(...)`, of the `Result` type expected, which
    /// cannot be inferred without one (E0262). `None` has no fields (E0278). Without a type, the arguments are
    /// still bound, for their own errors.
    BoundExpression bindBuiltinCall(
            Expression.NameExpression name, Expression.CallExpression call, @Nullable Type expected) {
        var variant = name.name();
        if (variant.equals(BuiltinVariants.SOME)) {
            return expected instanceof OptionType option
                    ? bindWithType(option, BuiltinVariants.SOME_TAG, variant, call)
                    : bindSome(call);
        }
        var type = variant.equals(BuiltinVariants.NONE) ? null : typeFromExpected(variant, expected, call.span());
        if (type == null) {
            for (var argument : call.arguments()) {
                expressions.bindValue(argument);
            }
            if (variant.equals(BuiltinVariants.NONE)) {
                context.report(
                        DiagnosticCode.WRONG_CONSTRUCTOR_FORM,
                        call.span(),
                        "variant 'None' has " + fieldsDescription(VariantForm.UNIT),
                        BuiltinVariants.NONE + writtenForm(VariantForm.UNIT));
            }
            return new BoundExpression.ErrorExpression(call.span());
        }
        var tag = variant.equals(BuiltinVariants.OK) ? BuiltinVariants.OK_TAG : BuiltinVariants.ERR_TAG;
        return bindWithType(type, tag, variant, call);
    }

    /// Returns `expected` if it is the type of the built-in variant `variant`, an `Option` for `None` and a `Result`
    /// for `Ok` and `Err`, or `null` after reporting that the type cannot be inferred at `span` (E0262), silently
    /// when `expected` is the error type.
    private @Nullable Type typeFromExpected(String variant, @Nullable Type expected, SourceSpan span) {
        var option = variant.equals(BuiltinVariants.NONE);
        if (option ? expected instanceof OptionType : expected instanceof ResultType) {
            return expected;
        }
        if (expected == null || !expected.isError()) {
            context.report(DiagnosticCode.TYPE_NOT_INFERRED, span, variant);
        }
        return null;
    }

    /// Binds `call`, a call of the built-in variant `variant` of tag `tag` of `type`, an `Option` or a `Result` that
    /// the position expects: its one argument is expected to be of its field's type, and no argument gives `()`,
    /// valid only where the field's type is `()` (design 3.7).
    private BoundExpression bindWithType(Type type, int tag, String variant, Expression.CallExpression call) {
        var field = BuiltinVariants.fieldsOf(type, tag).getFirst();
        var span = call.span();
        if (call.arguments().size() > 1) {
            for (var argument : call.arguments()) {
                expressions.bindValue(argument);
            }
            expressions.reportArgumentCount(variant, 1, call.arguments().size(), span);
            return new BoundExpression.ErrorExpression(span);
        }
        if (call.arguments().isEmpty()) {
            return bindWithoutValue(type, tag, field, span);
        }
        var value = expressions.bindAs(call.arguments().getFirst(), field.type());
        return value.type().isError()
                ? new BoundExpression.ErrorExpression(span)
                : variantConstruction(type, tag, List.of(new BoundFieldValue(field, value)), span);
    }

    /// Binds `Some()`, `Ok()` or `Err()` of `type`, which holds `()` in its field `field`, or reports that the field
    /// holds another type (E0210).
    private BoundExpression bindWithoutValue(Type type, int tag, FieldSymbol field, SourceSpan span) {
        if (!field.type().equals(BuiltinType.UNIT)) {
            context.report(
                    DiagnosticCode.TYPE_MISMATCH, span, field.type().displayName(), BuiltinType.UNIT.displayName());
            return new BoundExpression.ErrorExpression(span);
        }
        return new BoundExpression.VariantConstruction(type, tag, List.of(), span);
    }

    /// Binds `Some(v)` or `Some()` where no `Option` is expected: of type `Option<type of v>` or `Option<()>`;
    /// `v` itself if it has the type `never`.
    private BoundExpression bindSome(Expression.CallExpression call) {
        var arguments = new ArrayList<BoundExpression>();
        for (var argument : call.arguments()) {
            arguments.add(expressions.bindValue(argument));
        }
        var span = call.span();
        if (arguments.size() > 1) {
            expressions.reportArgumentCount(BuiltinVariants.SOME, 1, arguments.size(), span);
            return new BoundExpression.ErrorExpression(span);
        }
        if (arguments.isEmpty()) {
            var unitOption = new OptionType(BuiltinType.UNIT);
            return new BoundExpression.VariantConstruction(unitOption, BuiltinVariants.SOME_TAG, List.of(), span);
        }
        return someOf(arguments.getFirst(), span);
    }

    /// Returns `Some(value)`, or `value` itself if it has the type `never`.
    private BoundExpression someOf(BoundExpression value, SourceSpan span) {
        if (NeverOperands.isNever(value)) {
            return value;
        }
        var type = optionTypeOf(value, span);
        if (type == null) {
            return new BoundExpression.ErrorExpression(span);
        }
        var field = BuiltinVariants.fieldsOf(type, BuiltinVariants.SOME_TAG).getFirst();
        return variantConstruction(type, BuiltinVariants.SOME_TAG, List.of(new BoundFieldValue(field, value)), span);
    }

    /// Returns the type of `Some(value)`, or `null` when `value` is erroneous or `null`, whose type says nothing of
    /// the `Option` meant (E0262), or when the `Option` of its type exceeds a limit (E0258, E0259, design 1.7).
    private @Nullable OptionType optionTypeOf(BoundExpression value, SourceSpan span) {
        if (value.type().isError()) {
            return null;
        }
        if (value.type() == NullType.NULL) {
            context.report(DiagnosticCode.TYPE_NOT_INFERRED, span, BuiltinVariants.SOME);
            return null;
        }
        var type = new OptionType(value.type());
        return context.types().fitsLimits(type, span) ? type : null;
    }

    /// Returns the variant of `sum` that `access` names, written in the form `form`, or `null` after reporting that
    /// it names none (E0230) or that the variant has another form (E0278). A variant of an erroneous sum type gives
    /// `null` silently.
    private @Nullable VariantSymbol resolveVariant(
            SumTypeSymbol sum, Expression.MemberAccess access, VariantForm form) {
        if (isErroneous(sum, access)) {
            return null;
        }
        context.recordSumTypeMembers(access.nameSpan(), sum);
        var variant = sum.variant(access.name());
        if (variant == null) {
            context.report(DiagnosticCode.MEMBER_NOT_FOUND, access.nameSpan(), sum.name(), access.name());
            return null;
        }
        context.recordVariant(access.nameSpan(), variant, sum);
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

    /// Returns whether `sum` is erroneous: its name, as `access` writes it, resolves to the error type. A type
    /// of an installed module never is.
    private boolean isErroneous(SumTypeSymbol sum, Expression.MemberAccess access) {
        if (context.isForeign(sum)) {
            return false;
        }
        var type = context.resolveType(
                TypeSyntax.Named.of(sum.name(), access.receiver().span()));
        return !type.equals(sum.type());
    }

    /// Returns how E0278 describes the fields of a variant of form `form`: `named fields`.
    static String fieldsDescription(VariantForm form) {
        return switch (form) {
            case NAMED -> "named fields";
            case POSITIONAL -> "positional fields";
            case UNIT -> "no fields";
        };
    }

    /// Returns what E0278 asks to write after a variant's path for its form `form`: ` { ... }`, `(...)` or nothing.
    static String writtenForm(VariantForm form) {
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
