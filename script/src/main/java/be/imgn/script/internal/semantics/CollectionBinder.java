package be.imgn.script.internal.semantics;

import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.semantics.ElementPlace.PlaceStep;
import be.imgn.script.internal.semantics.LocalVariable.LocalKind;
import be.imgn.script.internal.syntax.Expression;
import be.imgn.script.internal.syntax.SourceSpan;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// Binds list literals, indexing and the members of arrays and lists (milestone 5 design 1.2, 1.3), and finds the
/// element places that assignments and changing methods reach (design 1.4).
///
/// A literal takes its type from its expected type, or from its first element whose type needs no expected type,
/// which then is the expected type of the others (M4 3.4's rule for branches). `get` and `removeLast` on an element
/// type holding a collection are unknown members until compound values can hold collections (plan, "Interim
/// rules").
final class CollectionBinder {

    private final BindingContext context;
    private final ExpressionBinder expressions;

    CollectionBinder(BindingContext context, ExpressionBinder expressions) {
        this.context = context;
        this.expressions = expressions;
    }

    /// Binds `[a, b, c]` or `[]` where a value of type `expected` is expected, if not `null`.
    BoundExpression bindLiteral(Expression.ListLiteral literal, @Nullable Type expected) {
        var span = literal.span();
        if (expected instanceof CollectionType collection) {
            if (literal.elements().isEmpty()) {
                return new BoundExpression.EmptyCollection(collection, span);
            }
            var elements = new ArrayList<BoundExpression>();
            for (var element : literal.elements()) {
                elements.add(expressions.bindAs(element, collection.elementType()));
            }
            return literalOf(collection, elements, span);
        }
        return bindInferredLiteral(literal);
    }

    /// Binds a literal without an expected collection type: a `List` of the type of its first element whose type
    /// needs no expected type and is neither `never`, the type of `null`, nor erroneous; E0262 if there is none.
    private BoundExpression bindInferredLiteral(Expression.ListLiteral literal) {
        var syntax = literal.elements();
        var bound = new ArrayList<@Nullable BoundExpression>();
        Type elementType = null;
        var erroneous = false;
        for (var element : syntax) {
            if (elementType != null || expressions.variants().needsExpectedType(element)) {
                bound.add(null);
                continue;
            }
            var value = expressions.bindValue(element);
            bound.add(value);
            erroneous |= value.type().isError();
            if (!value.type().isError() && value.type() != NeverType.NEVER && value.type() != NullType.NULL) {
                elementType = value.type();
            }
        }
        if (elementType == null) {
            if (!erroneous) {
                context.report(DiagnosticCode.TYPE_NOT_INFERRED, literal.span(), context.sourceText(literal.span()));
            }
            return new BoundExpression.ErrorExpression(literal.span());
        }
        var type = new ListType(elementType);
        if (!context.types().fitsLimits(type, literal.span())) {
            return new BoundExpression.ErrorExpression(literal.span());
        }
        var elements = new ArrayList<BoundExpression>();
        for (var index = 0; index < syntax.size(); index++) {
            var value = bound.get(index);
            elements.add(
                    value == null
                            ? expressions.bindAs(syntax.get(index), elementType)
                            : context.requireType(value, elementType));
        }
        return literalOf(type, elements, literal.span());
    }

    /// Returns the literal of type `type` holding `elements`: erroneous if one of them is, and the evaluation of the
    /// elements up to the first of type `never` if there is one.
    private static BoundExpression literalOf(CollectionType type, List<BoundExpression> elements, SourceSpan span) {
        for (var element : elements) {
            if (element.type().isError()) {
                return new BoundExpression.ErrorExpression(span);
            }
        }
        var never = NeverOperands.firstNever(elements, span);
        return never == null ? new BoundExpression.ListLiteral(type, elements, span) : never;
    }

    /// Binds `receiver[index]`: an element of an array or a list, at an `i32` index. Indexing any other type is
    /// E0288.
    BoundExpression bindIndex(Expression.IndexExpression index) {
        var receiver = expressions.bindValue(index.receiver());
        if (receiver.type() instanceof CollectionType) {
            var position = expressions.bindAs(index.index(), BuiltinType.I32);
            if (position.type().isError()) {
                return new BoundExpression.ErrorExpression(index.span());
            }
            var never = NeverOperands.firstNever(List.of(receiver, position), index.span());
            return never == null ? new BoundExpression.ElementRead(receiver, position, index.span()) : never;
        }
        expressions.bindValue(index.index());
        if (NeverOperands.isNever(receiver)) {
            return receiver;
        }
        if (!receiver.type().isError()) {
            context.report(
                    DiagnosticCode.NOT_INDEXABLE,
                    index.receiver().span(),
                    receiver.type().displayName());
        }
        return new BoundExpression.ErrorExpression(index.span());
    }

    /// Binds `receiver.name` used as a value, where `receiver` is an array or a list: its `length`.
    BoundExpression bindProperty(BoundExpression receiver, CollectionType type, Expression.MemberAccess access) {
        var member = resolve(type, access);
        if (member == null) {
            return new BoundExpression.ErrorExpression(access.span());
        }
        if (!member.property()) {
            context.report(DiagnosticCode.FUNCTION_NOT_CALLED, access.nameSpan(), access.name());
            return new BoundExpression.ErrorExpression(access.span());
        }
        return new BoundExpression.CollectionCall(member, receiver, List.of(), BuiltinType.I32, access.span());
    }

    /// Binds `receiver.name(arguments)`, where `receiver` is an array or a list: `get`, or a method that changes it,
    /// which needs a place (E0216, E0284).
    BoundExpression bindMethodCall(
            BoundExpression receiver,
            CollectionType type,
            Expression.MemberAccess access,
            Expression.CallExpression call) {
        var member = resolve(type, access);
        var parameterTypes = member == null ? List.<Type>of() : parameterTypesOf(member, type);
        var arguments = expressions.bindArgumentValues(call.arguments(), parameterTypes);
        var checked = member == null ? null : checkedArguments(member, parameterTypes, arguments, access, call);
        if (member == null || checked == null) {
            return new BoundExpression.ErrorExpression(call.span());
        }
        var resultType = resultTypeOf(member, type);
        if (member.changing()) {
            return bindChange(member, receiver, checked, resultType, access, call);
        }
        var operands = new ArrayList<BoundExpression>();
        operands.add(receiver);
        operands.addAll(checked);
        var never = NeverOperands.firstNever(operands, call.span());
        return never == null
                ? new BoundExpression.CollectionCall(member, receiver, checked, resultType, call.span())
                : never;
    }

    /// Returns the `arguments` of a call of `member` checked against `parameterTypes`, or `null` if the member is
    /// a property (E0208), or an argument does not fit.
    private @Nullable List<BoundExpression> checkedArguments(
            CollectionMember member,
            List<Type> parameterTypes,
            List<BoundExpression> arguments,
            Expression.MemberAccess access,
            Expression.CallExpression call) {
        if (member.property()) {
            context.report(DiagnosticCode.NOT_CALLABLE, access.span(), BuiltinType.I32.displayName());
            return null;
        }
        var checked = expressions.checkArguments(member.memberName(), parameterTypes, arguments, call.span());
        return checked == null
                        || checked.stream().anyMatch(argument -> argument.type().isError())
                ? null
                : checked;
    }

    /// Binds the call of `member`, which changes its collection, on `receiver`: the receiver must be a place.
    private BoundExpression bindChange(
            CollectionMember member,
            BoundExpression receiver,
            List<BoundExpression> checked,
            Type resultType,
            Expression.MemberAccess access,
            Expression.CallExpression call) {
        var place = placeOf(receiver, access.receiver(), Change.method(member));
        if (place == null) {
            return new BoundExpression.ErrorExpression(call.span());
        }
        var never = NeverOperands.firstNever(Operands.placeOperands(place, checked), call.span());
        return never == null
                ? new BoundExpression.CollectionChange(member, place, checked, resultType, call.span())
                : never;
    }

    /// Returns the member of `type` that `access` names, or `null` after reporting that it has none (E0230): an
    /// unknown name, or, until compound values can hold collections, `get` and `removeLast` on an element type that
    /// holds one.
    private @Nullable CollectionMember resolve(CollectionType type, Expression.MemberAccess access) {
        var member = CollectionMember.lookup(type, access.name());
        var holdsCollection = context.layouts().holdsCollection(type.elementType());
        var takesElementOut = member == CollectionMember.GET || member == CollectionMember.REMOVE_LAST;
        if (member == null || (takesElementOut && holdsCollection)) {
            context.report(DiagnosticCode.MEMBER_NOT_FOUND, access.nameSpan(), type.displayName(), access.name());
            return null;
        }
        return member;
    }

    private static List<Type> parameterTypesOf(CollectionMember member, CollectionType type) {
        return switch (member) {
            case LENGTH, REMOVE_LAST -> List.of();
            case GET -> List.of(BuiltinType.I32);
            case ADD -> List.of(type.elementType());
        };
    }

    private static Type resultTypeOf(CollectionMember member, CollectionType type) {
        return switch (member) {
            case LENGTH -> BuiltinType.I32;
            case GET, REMOVE_LAST -> new OptionType(type.elementType());
            case ADD -> BuiltinType.UNIT;
        };
    }

    /// Returns the place that `value`, bound from `syntax`, reads, for `change`: a `var` local or module
    /// variable, then fields and elements. Returns `null` after reporting why it is not one: E0216 when its
    /// root is a variable or constant that cannot be changed, E0240 for a read-only global variable, E0284
    /// (for a method) or E0107 (for an assignment) when it reads no variable.
    @Nullable
    ElementPlace placeOf(BoundExpression value, Expression syntax, Change change) {
        var steps = new ArrayDeque<PlaceStep>();
        var root = value;
        while (true) {
            if (root instanceof BoundExpression.ElementRead read) {
                steps.addFirst(new PlaceStep.ElementStep(
                        (CollectionType) read.collection().type(), read.index()));
                root = read.collection();
            } else if (root instanceof BoundExpression.FieldRead read) {
                steps.addFirst(new PlaceStep.FieldStep(read.field()));
                root = read.target();
            } else {
                break;
            }
        }
        var placeRoot = rootOf(root);
        if (placeRoot != null) {
            return new ElementPlace(placeRoot, List.copyOf(steps), value.type());
        }
        if (!root.type().isError()) {
            reportNotAPlace(root, syntax, change);
        }
        return null;
    }

    private static FieldPlace.@Nullable PlaceRoot rootOf(BoundExpression root) {
        if (root instanceof BoundExpression.LocalRead read
                && (read.variable().kind() == LocalKind.VAR
                        || read.variable().type().isError())) {
            return new FieldPlace.PlaceRoot.LocalRoot(read.variable());
        }
        if (root instanceof BoundExpression.ModuleVariableRead read
                && read.variable().mutable()) {
            return new FieldPlace.PlaceRoot.ModuleVariableRoot(read.variable());
        }
        if (root instanceof BoundExpression.GlobalVariableRead read
                && !read.signature().readOnly()) {
            return new FieldPlace.PlaceRoot.GlobalVariableRoot(read.path(), read.signature());
        }
        return null;
    }

    private void reportNotAPlace(BoundExpression root, Expression syntax, Change change) {
        var rootName = rootNameOf(syntax);
        switch (root) {
            case BoundExpression.LocalRead read ->
                reportNotChangeable(
                        read.variable().name(), read.variable().kind().description(), syntax);
            case BoundExpression.ModuleVariableRead read ->
                reportNotChangeable(read.variable().name(), LocalKind.LET.description(), syntax);
            case BoundExpression.GlobalVariableRead _ ->
                context.report(DiagnosticCode.READ_ONLY_ASSIGNED, syntax.span(), context.sourceText(syntax.span()));
            default -> {
                if (rootName != null && context.scope().lookup(rootName) instanceof ConstantSymbol) {
                    reportNotChangeable(rootName, "a constant", syntax);
                } else if (change.method() != null) {
                    context.report(
                            DiagnosticCode.CHANGE_NEEDS_PLACE,
                            syntax.span(),
                            "'" + change.method().memberName() + "' changes its collection");
                } else {
                    context.report(DiagnosticCode.ONLY_VARIABLE_ASSIGNABLE, syntax.span());
                }
            }
        }
    }

    private void reportNotChangeable(String name, String description, Expression syntax) {
        context.report(DiagnosticCode.NOT_ASSIGNABLE, syntax.span(), "change", name, "it is " + description);
    }

    /// Returns the name at the root of the place `syntax` writes, if it is a name followed by fields and indices.
    private static @Nullable String rootNameOf(Expression syntax) {
        var current = syntax;
        while (true) {
            switch (current) {
                case Expression.MemberAccess access -> current = access.receiver();
                case Expression.IndexExpression index -> current = index.receiver();
                case Expression.ParenthesizedExpression parenthesized -> current = parenthesized.inner();
                case Expression.NameExpression name -> {
                    return name.name();
                }
                default -> {
                    return null;
                }
            }
        }
    }

    /// What changes a place: a changing method, or an assignment when `method` is `null`.
    record Change(@Nullable CollectionMember method) {

        static Change method(CollectionMember method) {
            return new Change(method);
        }

        static Change assignment() {
            return new Change(null);
        }
    }
}
