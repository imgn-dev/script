package be.imgn.script.internal.semantics;

import static java.util.Objects.requireNonNull;

import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.semantics.ElementPlace.PlaceStep;
import be.imgn.script.internal.semantics.LocalVariable.LocalKind;
import be.imgn.script.internal.syntax.Expression;
import be.imgn.script.internal.syntax.SourceSpan;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

/// Binds list and map literals, `filled`, indexing and the members of arrays, lists and maps (milestone 5 design 1.2,
/// 1.3), and finds the element places that assignments and changing methods reach (design 1.4).
///
/// A literal takes its type from its expected type, or from its first element whose type needs no expected type,
/// which then is the expected type of the others (M4 3.4's rule for branches); a map literal infers its key type and
/// its value type apart.
final class CollectionBinder {

    static final String ARRAY = "Array";

    static final String LIST = "List";

    /// The static member of `Array` and `List` that makes a collection of copies of a value.
    private static final String FILLED = "filled";

    /// How a type mismatch names the type of the key that `sortBy` expects, which its key function decides.
    private static final String KEY_TYPE_NAME = "K";

    private final BindingContext context;
    private final ExpressionBinder expressions;

    CollectionBinder(BindingContext context, ExpressionBinder expressions) {
        this.context = context;
        this.expressions = expressions;
    }

    /// Binds `[a, b, c]` or `[]` where a value of type `expected` is expected, if not `null`.
    BoundExpression bindLiteral(Expression.ListLiteral literal, @Nullable Type expected) {
        var span = literal.span();
        if (expected instanceof CollectionType collection && !(collection instanceof MapType)) {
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

    /// Binds `[k: v, ...]` or `[:]` where a value of type `expected` is expected, if not `null`.
    BoundExpression bindMapLiteral(Expression.MapLiteral literal, @Nullable Type expected) {
        var span = literal.span();
        if (expected instanceof MapType map) {
            if (literal.entries().isEmpty()) {
                return new BoundExpression.EmptyCollection(map, span);
            }
            var keys = new ArrayList<BoundExpression>();
            var values = new ArrayList<BoundExpression>();
            for (var entry : literal.entries()) {
                keys.add(expressions.bindAs(entry.key(), map.keyType()));
                values.add(expressions.bindAs(entry.value(), map.valueType()));
            }
            return mapLiteralOf(map, keys, values, span);
        }
        return bindInferredMapLiteral(literal);
    }

    /// Binds a map literal without an expected map type: a `Map` of the type of its first key, and the type of its
    /// first value, that need no expected type and are neither `never`, the type of `null`, nor erroneous; E0262
    /// if there are none. Keys and values are bound in written order.
    private BoundExpression bindInferredMapLiteral(Expression.MapLiteral literal) {
        var span = literal.span();
        var syntax = new ArrayList<Expression>();
        for (var entry : literal.entries()) {
            syntax.add(entry.key());
            syntax.add(entry.value());
        }
        var bound = new ArrayList<@Nullable BoundExpression>();
        var types = new @Nullable Type[2];
        var erroneous = inferEntryTypes(syntax, bound, types);
        var keyType = types[0];
        var valueType = types[1];
        if (keyType == null || valueType == null) {
            if (!erroneous) {
                context.report(DiagnosticCode.TYPE_NOT_INFERRED, span, context.sourceText(span));
            }
            return new BoundExpression.ErrorExpression(span);
        }
        var type = new MapType(keyType, valueType);
        if (!MapKeys.isValidKey(keyType)) {
            context.report(
                    DiagnosticCode.INVALID_MAP_KEY,
                    literal.entries().getFirst().key().span(),
                    keyType.displayName());
            return new BoundExpression.ErrorExpression(span);
        }
        if (!context.types().fitsLimits(type, span)) {
            return new BoundExpression.ErrorExpression(span);
        }
        var keys = new ArrayList<BoundExpression>();
        var values = new ArrayList<BoundExpression>();
        for (var index = 0; index < syntax.size(); index++) {
            var elementType = index % 2 == 0 ? keyType : valueType;
            var value = bound.get(index);
            var checked = value == null
                    ? expressions.bindAs(syntax.get(index), elementType)
                    : context.requireType(value, elementType);
            (index % 2 == 0 ? keys : values).add(checked);
        }
        return mapLiteralOf(type, keys, values, span);
    }

    /// Binds `syntax`, the keys and values of a map literal alternately, up to the first key and the first
    /// value whose types need no expected type, into `bound` (`null` for those left for later), and records
    /// those types in `types`: the key's first, then the value's, `null` while there is none. Returns whether
    /// one was erroneous.
    private boolean inferEntryTypes(
            List<Expression> syntax, List<@Nullable BoundExpression> bound, @Nullable Type[] types) {
        var erroneous = false;
        for (var index = 0; index < syntax.size(); index++) {
            var element = syntax.get(index);
            var parity = index % 2;
            if (types[parity] != null || expressions.variants().needsExpectedType(element)) {
                bound.add(null);
                continue;
            }
            var value = expressions.bindValue(element);
            bound.add(value);
            erroneous |= value.type().isError();
            if (!value.type().isError() && value.type() != NeverType.NEVER && value.type() != NullType.NULL) {
                types[parity] = value.type();
            }
        }
        return erroneous;
    }

    /// Returns the map literal of type `type` holding `keys` and `values`: erroneous if one of them is, and the
    /// evaluation of the keys and values up to the first of type `never` if there is one.
    private static BoundExpression mapLiteralOf(
            MapType type, List<BoundExpression> keys, List<BoundExpression> values, SourceSpan span) {
        var literal = new BoundExpression.MapLiteral(type, keys, values, span);
        var operands = literal.operands();
        for (var operand : operands) {
            if (operand.type().isError()) {
                return new BoundExpression.ErrorExpression(span);
            }
        }
        var never = NeverOperands.firstNever(operands, span);
        return never == null ? literal : never;
    }

    /// Returns whether `access`, whose receiver is the predeclared name `receiver`, is `Array.filled` or
    /// `List.filled`.
    static boolean namesFilled(PredeclaredNames.PredeclaredName receiver, Expression.MemberAccess access) {
        return (receiver.name().equals(ARRAY) || receiver.name().equals(LIST))
                && access.name().equals(FILLED);
    }

    /// Binds `Array.filled(length, value)` or `List.filled(length, value)`, as `typeName` says, where a value of type
    /// `expected` is expected, if not `null`: the element type is the expected collection type's, which `value` is
    /// expected to be of; without one, it is the type of `value`, which must then need no expected type (E0262).
    BoundExpression bindFilled(String typeName, Expression.CallExpression call, @Nullable Type expected) {
        var span = call.span();
        var name = typeName + "." + FILLED;
        var syntax = call.arguments();
        if (!(expected instanceof CollectionType)
                && syntax.size() == 2
                && expressions.variants().needsExpectedType(syntax.getLast())) {
            expressions.bindValue(syntax.getFirst());
            context.report(DiagnosticCode.TYPE_NOT_INFERRED, span, context.sourceText(span));
            return new BoundExpression.ErrorExpression(span);
        }
        var elementType = expected instanceof CollectionType collection ? collection.elementType() : null;
        var arguments = expressions.bindArgumentValues(
                syntax, elementType == null ? List.of(BuiltinType.I32) : List.of(BuiltinType.I32, elementType));
        if (elementType == null && arguments.size() == 2) {
            elementType = inferredElementType(arguments.getLast(), span);
        }
        return elementType == null
                ? erroneousFilled(name, arguments, span)
                : filledOf(typeName, elementType, arguments, span);
    }

    /// Returns the call of `typeName.filled` with `arguments`, bound, whose element type is `elementType`.
    private BoundExpression filledOf(
            String typeName, Type elementType, List<BoundExpression> arguments, SourceSpan span) {
        var name = typeName + "." + FILLED;
        var type = typeName.equals(ARRAY) ? new ArrayType(elementType) : new ListType(elementType);
        var checked = expressions.checkArguments(name, List.of(BuiltinType.I32, elementType), arguments, span);
        if (checked == null
                || checked.stream().anyMatch(argument -> argument.type().isError())
                || !context.types().fitsLimits(type, span)) {
            return new BoundExpression.ErrorExpression(span);
        }
        var never = NeverOperands.firstNever(checked, span);
        return never == null
                ? new BoundExpression.FilledCollection(type, checked.getFirst(), checked.getLast(), span)
                : never;
    }

    /// Returns the type of `value`, the value of `filled` without an expected type, as its element type; `null` when
    /// it is erroneous, `never` (whose evaluation the call keeps), or the type of `null` (E0262).
    private @Nullable Type inferredElementType(BoundExpression value, SourceSpan span) {
        var type = value.type();
        if (type == NullType.NULL) {
            context.report(DiagnosticCode.TYPE_NOT_INFERRED, span, context.sourceText(span));
            return null;
        }
        return type.isError() || type == NeverType.NEVER ? null : type;
    }

    /// Returns what a call of `filled` whose element type is unknown is: the evaluation of its arguments up to the
    /// first of type `never`, if there is one, after its argument count is checked; erroneous otherwise.
    private BoundExpression erroneousFilled(String name, List<BoundExpression> arguments, SourceSpan span) {
        if (arguments.size() != 2) {
            expressions.reportArgumentCount(name, 2, arguments.size(), span);
            return new BoundExpression.ErrorExpression(span);
        }
        var never = NeverOperands.firstNever(arguments, span);
        return never == null ? new BoundExpression.ErrorExpression(span) : never;
    }

    /// Binds `receiver[index]`: an element of an array or a list, at an `i32` index, or the value of a map's key, of
    /// its key type. Indexing any other type is E0288.
    BoundExpression bindIndex(Expression.IndexExpression index) {
        var receiver = expressions.bindValue(index.receiver());
        if (receiver.type() instanceof CollectionType collection) {
            var position = expressions.bindAs(index.index(), indexTypeOf(collection));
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

    /// Returns the type of the index of `collection`: `i32`, or a map's key type.
    static Type indexTypeOf(CollectionType collection) {
        return collection instanceof MapType map ? map.keyType() : BuiltinType.I32;
    }

    /// Binds `receiver.name` used as a value, where `receiver` is an array, a list or a map: its `length`.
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

    /// Binds `receiver.name(arguments)`, where `receiver` is an array, a list or a map: `get`, `contains`, `toList`
    /// or `toArray`, or a method that changes it, which needs a place (E0216, E0284).
    BoundExpression bindMethodCall(
            BoundExpression receiver,
            CollectionType type,
            Expression.MemberAccess access,
            Expression.CallExpression call) {
        var member = resolve(type, access);
        if (member != null && member.sortsByKey()) {
            return bindSortBy(member, receiver, type, access, call);
        }
        var parameterTypes = member == null ? List.<Type>of() : parameterTypesOf(member, type);
        var arguments = expressions.bindArgumentValues(call.arguments(), parameterTypes);
        var checked = member == null ? null : checkedArguments(member, parameterTypes, arguments, access, call);
        if (member == null || checked == null || (member.reorders() && !isSortable(type, member, access))) {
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

    /// Binds `receiver.sortBy(key)` or `receiver.sortByDescending(key)`, as `member` says (milestone 6 design 4.1):
    /// `key` takes an element and gives a key of type `i32`, `f32` or `string` (E0293); a lambda takes its
    /// parameter type from the element type and its result type from its body.
    private BoundExpression bindSortBy(
            CollectionMember member,
            BoundExpression receiver,
            CollectionType type,
            Expression.MemberAccess access,
            Expression.CallExpression call) {
        var syntax = call.arguments();
        if (syntax.size() != 1) {
            expressions.bindArgumentValues(syntax, List.of());
            expressions.reportArgumentCount(member.memberName(), 1, syntax.size(), call.span());
            return new BoundExpression.ErrorExpression(call.span());
        }
        var key = bindKeyFunction(syntax.getFirst(), type.elementType());
        if (key == null) {
            return new BoundExpression.ErrorExpression(call.span());
        }
        return bindChange(member, receiver, List.of(key), BuiltinType.UNIT, access, call);
    }

    /// Binds `syntax`, the key function of `sortBy` over elements of type `elementType`, and returns it, or `null`
    /// after reporting that it is no function from `elementType` (E0210, which names the key's type `K`) or that
    /// its keys do not sort (E0293).
    private @Nullable BoundExpression bindKeyFunction(Expression syntax, Type elementType) {
        var unwrapped = syntax;
        while (unwrapped instanceof Expression.ParenthesizedExpression parenthesized) {
            unwrapped = parenthesized.inner();
        }
        var expected = new FunctionType(List.of(elementType), BuiltinType.UNIT);
        var key = unwrapped instanceof Expression.Lambda lambda
                ? expressions.lambdas().bindKey(lambda, expected)
                : expressions.bindValue(syntax);
        return isKeyFunction(syntax, key.type(), elementType) ? key : null;
    }

    /// Returns whether `keyType`, the type of the key function `syntax` of `sortBy` over elements of type
    /// `elementType`, is a function from `elementType` to an ordered type, or `never`; reports it otherwise,
    /// unless it is erroneous.
    private boolean isKeyFunction(Expression syntax, Type keyType, Type elementType) {
        if (keyType.isError() || keyType == NeverType.NEVER) {
            return !keyType.isError();
        }
        if (!(keyType instanceof FunctionType function)
                || !function.parameterTypes().equals(List.of(elementType))) {
            context.report(
                    DiagnosticCode.TYPE_MISMATCH,
                    syntax.span(),
                    "fn(" + elementType.displayName() + ") -> " + KEY_TYPE_NAME,
                    keyType.displayName());
            return false;
        }
        if (!isOrdered(function.resultType())) {
            context.report(
                    DiagnosticCode.NOT_SORTABLE,
                    syntax.span(),
                    String.format(
                            Locale.ROOT,
                            "a sort key must be of type i32, i64, f32 or string, found '%s'",
                            function.resultType().displayName()));
            return false;
        }
        return true;
    }

    /// Returns whether `member`, which reorders its collection of type `type`, can sort its elements, after
    /// reporting that `sort` or `sortDescending` cannot (E0293). `sortBy` and `sortByDescending` check their key
    /// instead.
    private boolean isSortable(CollectionType type, CollectionMember member, Expression.MemberAccess access) {
        var elementType = type.elementType();
        if (member.sortsByKey() || isOrdered(elementType) || elementType.isError()) {
            return true;
        }
        context.report(
                DiagnosticCode.NOT_SORTABLE,
                access.nameSpan(),
                String.format(
                        Locale.ROOT,
                        "'%s' cannot be sorted: '%s' needs elements of type i32, i64, f32 or string; use 'sortBy'",
                        type.displayName(),
                        member.memberName()));
        return false;
    }

    /// Returns whether values of `type` have the order a sort uses: `i32`, `i64`, `f32` or `string` (design 4.1).
    private static boolean isOrdered(Type type) {
        return type.equals(BuiltinType.I32)
                || type.equals(BuiltinType.I64)
                || type.equals(BuiltinType.F32)
                || type.equals(BuiltinType.STRING);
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
        if (member.reorders() && place.root() instanceof FieldPlace.PlaceRoot.HostArrayRoot(var path, var _)) {
            context.report(DiagnosticCode.HOST_ARRAY_ASSIGNED, access.receiver().span(), path);
            return new BoundExpression.ErrorExpression(call.span());
        }
        var never = NeverOperands.firstNever(Operands.placeOperands(place, checked), call.span());
        return never == null
                ? new BoundExpression.CollectionChange(member, place, checked, resultType, call.span())
                : never;
    }

    /// Returns the member of `type` that `access` names, or `null` after reporting that it has none (E0230).
    private @Nullable CollectionMember resolve(CollectionType type, Expression.MemberAccess access) {
        var member = CollectionMember.lookup(type, access.name());
        if (member == null) {
            context.report(DiagnosticCode.MEMBER_NOT_FOUND, access.nameSpan(), type.displayName(), access.name());
            return null;
        }
        context.recordBuiltin(access.nameSpan(), access.name(), memberTypeOf(member, type));
        return member;
    }

    /// Returns how an editor writes the type of `member` of a collection of type `type`: the type of its value for
    /// a property, its function type for a method, the key's type named `K` for `sortBy` and `sortByDescending`.
    static String memberTypeOf(CollectionMember member, CollectionType type) {
        if (member.property()) {
            return resultTypeOf(member, type).displayName();
        }
        if (member.sortsByKey()) {
            return "fn(fn(" + type.elementType().displayName() + ") -> K)";
        }
        return new FunctionType(parameterTypesOf(member, type), resultTypeOf(member, type)).displayName();
    }

    private static List<Type> parameterTypesOf(CollectionMember member, CollectionType type) {
        return switch (member) {
            case LENGTH, TO_LIST, TO_ARRAY, REMOVE_LAST, CLEAR, SORT, SORT_DESCENDING -> List.of();
            case GET, CONTAINS, REMOVE, REMOVE_AT, SWAP_REMOVE -> List.of(indexTypeOf(type));
            case ADD -> List.of(type.elementType());
            case INSERT -> List.of(BuiltinType.I32, type.elementType());
            case REMOVE_WHERE, INDEX_WHERE, FIND, ANY -> List.of(predicateOf(type));
            case SORT_BY, SORT_BY_DESCENDING -> throw new IllegalStateException("bound apart: " + member);
        };
    }

    private static Type resultTypeOf(CollectionMember member, CollectionType type) {
        return switch (member) {
            case LENGTH, REMOVE_WHERE -> BuiltinType.I32;
            case CONTAINS, ANY -> BuiltinType.BOOL;
            case GET, REMOVE_LAST, REMOVE, FIND -> new OptionType(type.elementType());
            case INDEX_WHERE -> new OptionType(BuiltinType.I32);
            case TO_LIST -> new ListType(type.elementType());
            case TO_ARRAY -> new ArrayType(type.elementType());
            case REMOVE_AT, SWAP_REMOVE -> type.elementType();
            case ADD, INSERT, CLEAR, SORT, SORT_DESCENDING, SORT_BY, SORT_BY_DESCENDING -> BuiltinType.UNIT;
        };
    }

    /// Returns the type of the predicate of `removeWhere` and of the searches over a collection of type `type`.
    private static FunctionType predicateOf(CollectionType type) {
        return new FunctionType(List.of(type.elementType()), BuiltinType.BOOL);
    }

    /// Returns the place that `value`, bound from `syntax`, reads, for `change`: a `var` local, a `for var` alias,
    /// a `var` module variable or a host array, then fields and elements. Returns `null` after reporting why it is
    /// not one: E0216 when its root is a variable or constant that cannot be changed, E0240 for a read-only global
    /// variable, E0284 (for a method or a `for var` loop) or E0107 (for an assignment) when it reads no variable.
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
        return switch (root) {
            case BoundExpression.LocalRead read
            when read.variable().kind() == LocalKind.VAR
                    || read.variable().kind() == LocalKind.ALIAS
                    || read.variable().type().isError() -> new FieldPlace.PlaceRoot.LocalRoot(read.variable());
            case BoundExpression.ModuleVariableRead read
            when read.variable().assignable() -> new FieldPlace.PlaceRoot.ModuleVariableRoot(read.variable());
            case BoundExpression.GlobalVariableRead read
            when !read.signature().readOnly() ->
                new FieldPlace.PlaceRoot.GlobalVariableRoot(read.path(), read.signature());
            case BoundExpression.HostArrayRead read ->
                new FieldPlace.PlaceRoot.HostArrayRoot(read.path(), read.signature());
            default -> null;
        };
    }

    private void reportNotAPlace(BoundExpression root, Expression syntax, Change change) {
        var rootName = rootNameOf(syntax);
        switch (root) {
            case BoundExpression.LocalRead read ->
                reportNotChangeable(
                        read.variable().name(), read.variable().kind().description(), syntax);
            case BoundExpression.ModuleVariableRead read
            when read.variable().importedFrom() != null ->
                context.reportOtherModules(
                        syntax.span(),
                        context.sourceText(syntax.span()),
                        requireNonNull(read.variable().importedFrom()));
            case BoundExpression.ModuleVariableRead read ->
                reportNotChangeable(read.variable().name(), LocalKind.LET.description(), syntax);
            case BoundExpression.GlobalVariableRead _ ->
                context.reportReadOnly(syntax.span(), context.sourceText(syntax.span()));
            default -> {
                if (rootName != null && context.scope().lookup(rootName) instanceof ConstantSymbol) {
                    reportNotChangeable(rootName, "a constant", syntax);
                } else if (change.needsPlace() != null) {
                    context.report(DiagnosticCode.CHANGE_NEEDS_PLACE, syntax.span(), change.needsPlace());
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

    /// What changes a place: a changing method, a `for var` loop, or an assignment.
    ///
    /// @param needsPlace why the change needs a place, as E0284 says it; `null` for an assignment, which E0107
    ///     reports
    record Change(@Nullable String needsPlace) {

        static Change method(CollectionMember method) {
            return new Change("'" + method.memberName() + "' changes its collection");
        }

        static Change forVar() {
            return new Change("'for var' changes the elements it iterates");
        }

        static Change assignment() {
            return new Change(null);
        }
    }
}
