package be.imgn.script.internal.semantics;

import static java.util.Objects.requireNonNull;

import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.semantics.PredeclaredNames.PredeclaredName;
import be.imgn.script.internal.syntax.Expression;
import be.imgn.script.internal.syntax.SourceSpan;
import java.util.ArrayList;
import java.util.List;
import java.util.StringJoiner;
import org.jspecify.annotations.Nullable;

/// Resolves member accesses (design 6.3, 6.4, 7): by receiver, the constants of the built-in types and namespaces
/// (`i32.max`, `math.pi`), the functions of namespaces (`math.sqrt(x)`), the members of global namespaces
/// (`character.current.MOD`, through [GlobalPathResolver]), and the methods and properties of values (`x.isNaN()`,
/// `s.length`). The static members of a declared Java class named as the receiver, and the members of a value of a
/// declared class or nullable type, are bound by [JavaMemberBinder] (milestone 3 design 4.1). The conversion forms of
/// `i32` and `f32` are bound by [JavaConversionFormBinder] (milestone 3 design 4.5).
final class MemberResolver {

    /// How diagnostics describe a method named through its type: `'Money.dollars' is a method, not a value`.
    private static final String METHOD_DESCRIPTION = "a method";

    private final BindingContext context;
    private final ExpressionBinder expressions;
    private final JavaConversionFormBinder conversionForms;
    private final EventBinder events;

    MemberResolver(BindingContext context, ExpressionBinder expressions) {
        this.context = context;
        this.expressions = expressions;
        this.conversionForms = new JavaConversionFormBinder(context, expressions);
        this.events = new EventBinder(context, expressions);
    }

    /// Binds `receiver.name` used as a value: a constant of a built-in type, a member of a global namespace, or a
    /// property of a value.
    BoundExpression bindValue(Expression.MemberAccess access) {
        var named = bindNamedMember(access);
        if (named != null) {
            return named;
        }
        var receiver = expressions.bindValue(access.receiver());
        context.recordValueMembers(access.nameSpan(), receiver.type());
        var declaredType = TypeSymbol.of(receiver.type());
        if (declaredType != null) {
            return expressions.structs().bindMember(receiver, declaredType, access);
        }
        return bindMemberOfValue(receiver, access);
    }

    /// Binds `access` as a value if it names an export of an imported module (milestone 6 design 6.2), a member
    /// of a predeclared namespace or a member of a global namespace; returns `null` if it names none of them.
    private @Nullable BoundExpression bindNamedMember(Expression.MemberAccess access) {
        if (events.handles(access)) {
            return events.bindValue(access);
        }
        var export = context.exportNamedBy(access);
        if (export != null) {
            return expressions.bindSymbolAsValue(export, asName(access));
        }
        var predeclared = predeclaredReceiver(access);
        if (predeclared != null
                && context.reportedUnavailable(predeclared, access.receiver().span())) {
            return new BoundExpression.ErrorExpression(access.span());
        }
        return predeclared == null ? bindGlobalMember(access) : bindPredeclaredMember(predeclared, access);
    }

    /// Returns `access`, a member of an imported module, as the name it stands for, as written: `combat.lastHit`.
    private Expression.NameExpression asName(Expression.MemberAccess access) {
        return new Expression.NameExpression(context.sourceText(access.span()), access.span());
    }

    /// Binds `receiver.name` where the receiver is a value that is not a struct or sum type: a member of a Java
    /// object, or a property of a built-in type. A value of type `never` never exists, so its member is never read
    /// (milestone 4 design 3.5): the receiver alone is evaluated.
    private BoundExpression bindMemberOfValue(BoundExpression receiver, Expression.MemberAccess access) {
        if (NeverOperands.isNever(receiver)) {
            return receiver;
        }
        if (receiver.type() instanceof CollectionType type) {
            return expressions.collections().bindProperty(receiver, type, access);
        }
        if (receiver.type() == SubscriptionType.SUBSCRIPTION || receiver.type() == CoroutineType.COROUTINE) {
            return bindHandleProperty(receiver, access);
        }
        return JavaMemberBinder.handles(receiver.type())
                ? expressions.javaMembers().bindInstanceMember(receiver, access)
                : bindProperty(receiver, access);
    }

    /// Returns whether `access` names a method through its type, `Money.dollars`, after reporting that it is not a
    /// value (E0231): a method is called on a value of its type (milestone 4 design 1.5).
    private boolean reportedMethodThroughType(Expression.MemberAccess access) {
        var receiver = ExpressionBinder.withoutParentheses(access.receiver());
        var type = context.typeNamedBy(receiver);
        if (type == null || type.method(access.name()) == null) {
            return false;
        }
        var written = context.sourceText(receiver.span()) + "." + access.name();
        context.report(DiagnosticCode.NOT_A_VALUE, access.span(), written, METHOD_DESCRIPTION);
        return true;
    }

    /// Returns whether `access`, used as a value, names a function through a type, after reporting it:
    /// `quat.fromAxisAngle`, which must be called (E0207), or a method, which is not a value (E0231).
    private boolean reportedFunctionThroughType(Expression.MemberAccess access) {
        if (namesFromAxisAngle(access)) {
            context.report(DiagnosticCode.FUNCTION_NOT_CALLED, access.nameSpan(), qualifiedName(access));
            return true;
        }
        return reportedMethodThroughType(access);
    }

    /// Returns whether `access` is `quat.fromAxisAngle`, the one member of a built-in struct named through its type
    /// (milestone 4 design 6.1); any other member named through a type is not a value (E0231).
    private boolean namesFromAxisAngle(Expression.MemberAccess access) {
        return ExpressionBinder.withoutParentheses(access.receiver()) instanceof Expression.NameExpression name
                && context.scope().lookup(name.name()) == BuiltinStructs.QUAT
                && access.name().equals(VectorOperators.FROM_AXIS_ANGLE);
    }

    /// Binds `receiver.name` used as a value where it is `quat.fromAxisAngle`, a function that must be called
    /// (E0207), or where `receiver` names a type of the module whose method it names (E0231), a sum type whose
    /// unit variant it names (milestone 4 design 2.2), a declared class or a global namespace, or returns `null` if
    /// it names none of them.
    private @Nullable BoundExpression bindGlobalMember(Expression.MemberAccess access) {
        if (reportedFunctionThroughType(access)) {
            return new BoundExpression.ErrorExpression(access.span());
        }
        var sum = expressions.variants().sumTypeNamedBy(access.receiver());
        if (sum != null) {
            return expressions.variants().bindUnit(sum, access);
        }
        var declaredClass = expressions.globalPaths().declaredClass(access.receiver());
        if (declaredClass != null) {
            return expressions.javaMembers().bindStaticMember(declaredClass, access);
        }
        var namespace = expressions.globalPaths().namespacePath(access.receiver());
        return namespace == null ? null : expressions.globalPaths().bindMember(namespace, access);
    }

    /// Binds `receiver.name` used as a value where `receiver` is a value of a built-in type: one of its properties.
    private BoundExpression bindProperty(BoundExpression receiver, Expression.MemberAccess access) {
        var member = resolve(receiver, access);
        if (member != null && !member.property()) {
            context.report(DiagnosticCode.FUNCTION_NOT_CALLED, access.nameSpan(), access.name());
            member = null;
        }
        return member == null
                ? new BoundExpression.ErrorExpression(access.span())
                : new BoundExpression.BuiltinCall(member, List.of(receiver), access.span());
    }

    /// Binds `receiver.name(arguments)` where a value of type `expected` is expected, if not `null`: a call of a
    /// function of a namespace, built-in or global, of `quat.fromAxisAngle` (milestone 4 design 6.1), of
    /// `Array.filled` or `List.filled` (milestone 5 design 1.2), or of a method of a value. Calling anything
    /// else is reported as the call of a value that cannot be called.
    BoundExpression bindCall(Expression.MemberAccess access, Expression.CallExpression call, @Nullable Type expected) {
        var named = bindNamedCall(access, call);
        if (named != null) {
            return named;
        }
        var predeclared = predeclaredReceiver(access);
        if (predeclared != null) {
            return bindPredeclaredCall(predeclared, access, call, expected);
        }
        if (namesFromAxisAngle(access)) {
            var arguments = expressions.bindArgumentValues(
                    call.arguments(), VectorOperators.fromAxisAngle().parameterTypes());
            return expressions.structs().bindFromAxisAngle(arguments, call);
        }
        var global = bindGlobalCall(access, call);
        return global == null ? bindMethodCall(access, call) : global;
    }

    /// Binds `access(arguments)` if `access` names something under `events` (milestone 6 design 9.4) or an
    /// export of an imported module (design 6.2): a function of an imported module is called as one of the
    /// module, any other export as a value; returns `null` if it names neither.
    private @Nullable BoundExpression bindNamedCall(Expression.MemberAccess access, Expression.CallExpression call) {
        if (events.handles(access)) {
            return events.bindCall(access, call);
        }
        var export = context.exportNamedBy(access);
        if (export == null) {
            return null;
        }
        return export instanceof FunctionSymbol function
                ? expressions.bindFunctionCall(function, call)
                : expressions.bindCallOfValue(access, call);
    }

    /// Binds `receiver.name(arguments)` where `receiver` names a type of the module whose method it names (E0231,
    /// the arguments still bound for their own errors), a sum type whose variant with positional fields it names
    /// (milestone 4 design 2.2), a declared class or a global namespace, or returns `null` if it names none of
    /// them.
    private @Nullable BoundExpression bindGlobalCall(Expression.MemberAccess access, Expression.CallExpression call) {
        if (reportedMethodThroughType(access)) {
            for (var argument : call.arguments()) {
                expressions.bindValue(argument);
            }
            return new BoundExpression.ErrorExpression(call.span());
        }
        var sum = expressions.variants().sumTypeNamedBy(access.receiver());
        if (sum != null) {
            return expressions.variants().bindPositional(sum, access, call);
        }
        var declaredClass = expressions.globalPaths().declaredClass(access.receiver());
        if (declaredClass != null) {
            return expressions.javaMembers().bindStaticCall(declaredClass, access, call);
        }
        var namespace = expressions.globalPaths().namespacePath(access.receiver());
        if (namespace != null) {
            context.recordNamespaceMembers(access.nameSpan(), namespace);
        }
        return namespace == null
                ? null
                : expressions.globalPaths().bindCall(namespace + "." + access.name(), access, call);
    }

    /// Binds `name.member(arguments)` where `name` is a predeclared name, unless it does not exist on the engine
    /// (E0314): a conversion form of `i32` or `f32`
    /// (milestone 3 design 4.5), `Array.filled` or `List.filled`, where a value of type `expected` is expected
    /// if not `null`, or a function of a namespace.
    private BoundExpression bindPredeclaredCall(
            PredeclaredName predeclared,
            Expression.MemberAccess access,
            Expression.CallExpression call,
            @Nullable Type expected) {
        if (context.reportedUnavailable(predeclared, access.receiver().span())) {
            expressions.bindArgumentValues(call.arguments(), List.of());
            return new BoundExpression.ErrorExpression(call.span());
        }
        if (CollectionBinder.namesFilled(predeclared, access)) {
            return expressions.collections().bindFilled(predeclared.name(), call, expected);
        }
        var conversionForm = JavaConversionForm.lookup(predeclared.name(), access.name());
        if (conversionForm != null) {
            return conversionForms.bind(conversionForm, call);
        }
        var forms = BuiltinTable.namespaceFunction(predeclared.name(), access.name());
        return forms.isEmpty() ? expressions.bindCallOfValue(access, call) : bindNamespaceCall(forms, access, call);
    }

    /// Binds `receiver.name(arguments)` where the receiver is a value: the call of one of its methods.
    private BoundExpression bindMethodCall(Expression.MemberAccess access, Expression.CallExpression call) {
        var receiver = expressions.bindValue(access.receiver());
        context.recordValueMembers(access.nameSpan(), receiver.type());
        if (NeverOperands.isNever(receiver)) {
            // A value of type `never` never exists, so its method is never called: only the arguments are checked.
            expressions.bindArgumentValues(call.arguments(), List.of());
            return receiver;
        }
        if (receiver.type() == SubscriptionType.SUBSCRIPTION) {
            return bindSubscriptionCall(receiver, access, call);
        }
        if (receiver.type() == CoroutineType.COROUTINE) {
            return bindCoroutineCall(receiver, access, call);
        }
        return receiver.type() instanceof CollectionType type
                ? expressions.collections().bindMethodCall(receiver, type, access, call)
                : bindValueMethodCall(receiver, access, call);
    }

    /// Binds `receiver.name(arguments)` where the receiver is a `Subscription` (milestone 6 design 9.3): its one
    /// member, `cancel()`, or a report of anything else, the arguments still bound for their own errors.
    private BoundExpression bindSubscriptionCall(
            BoundExpression receiver, Expression.MemberAccess access, Expression.CallExpression call) {
        var arguments = expressions.bindArgumentValues(call.arguments(), List.of());
        var cancel = BoundExpression.SubscriptionMember.CANCEL;
        if (!access.name().equals(cancel.methodName())) {
            reportSubscriptionMember(receiver, access);
            return new BoundExpression.ErrorExpression(call.span());
        }
        if (!arguments.isEmpty()) {
            expressions.reportArgumentCount(cancel.methodName(), 0, arguments.size(), call.span());
            return new BoundExpression.ErrorExpression(call.span());
        }
        return new BoundExpression.SubscriptionCall(cancel, "", receiver, call.span());
    }

    /// Binds `receiver.name` where the receiver is a `Subscription` or a `Coroutine` handle: the handle's property
    /// `done` (milestone 10 design 2.5), or a report of anything else, a subscription having no property.
    private BoundExpression bindHandleProperty(BoundExpression receiver, Expression.MemberAccess access) {
        if (receiver.type() == SubscriptionType.SUBSCRIPTION) {
            reportSubscriptionMember(receiver, access);
            return new BoundExpression.ErrorExpression(access.span());
        }
        if (access.name().equals(BoundExpression.CoroutineMember.DONE.memberName())) {
            return new BoundExpression.CoroutineCall(BoundExpression.CoroutineMember.DONE, receiver, access.span());
        }
        reportCoroutineMember(receiver, access);
        return new BoundExpression.ErrorExpression(access.span());
    }

    /// Binds `receiver.name(arguments)` where the receiver is a `Coroutine` handle (milestone 10 design 2.5): its
    /// method `cancel()`, or a report of anything else, the arguments still bound for their own errors: calling
    /// `done` calls a `bool` (E0208).
    private BoundExpression bindCoroutineCall(
            BoundExpression receiver, Expression.MemberAccess access, Expression.CallExpression call) {
        var arguments = expressions.bindArgumentValues(call.arguments(), List.of());
        var cancel = BoundExpression.CoroutineMember.CANCEL;
        if (access.name().equals(BoundExpression.CoroutineMember.DONE.memberName())) {
            context.report(DiagnosticCode.NOT_CALLABLE, access.span(), BuiltinType.BOOL.displayName());
            return new BoundExpression.ErrorExpression(call.span());
        }
        if (!access.name().equals(cancel.memberName())) {
            reportCoroutineMember(receiver, access);
            return new BoundExpression.ErrorExpression(call.span());
        }
        if (!arguments.isEmpty()) {
            expressions.reportArgumentCount(cancel.memberName(), 0, arguments.size(), call.span());
            return new BoundExpression.ErrorExpression(call.span());
        }
        return new BoundExpression.CoroutineCall(cancel, receiver, call.span());
    }

    /// Reports `access`, a member of the handle `receiver` that is neither its property `done` read nor its method
    /// `cancel` called: `cancel` must be called (E0207), and a handle has no other member (E0230).
    private void reportCoroutineMember(BoundExpression receiver, Expression.MemberAccess access) {
        if (access.name().equals(BoundExpression.CoroutineMember.CANCEL.memberName())) {
            context.report(DiagnosticCode.FUNCTION_NOT_CALLED, access.nameSpan(), access.name());
        } else {
            context.report(
                    DiagnosticCode.MEMBER_NOT_FOUND,
                    access.nameSpan(),
                    receiver.type().displayName(),
                    access.name());
        }
    }

    /// Reports `access`, a member of the subscription `receiver` that is not called, or not `cancel`: `cancel`
    /// must be called (E0207), and a subscription has no other member (E0230).
    private void reportSubscriptionMember(BoundExpression receiver, Expression.MemberAccess access) {
        if (access.name().equals(BoundExpression.SubscriptionMember.CANCEL.methodName())) {
            context.report(DiagnosticCode.FUNCTION_NOT_CALLED, access.nameSpan(), access.name());
        } else {
            context.report(
                    DiagnosticCode.MEMBER_NOT_FOUND,
                    access.nameSpan(),
                    receiver.type().displayName(),
                    access.name());
        }
    }

    /// Binds `receiver.name(arguments)` where the receiver is a value of a Java, declared or built-in type.
    private BoundExpression bindValueMethodCall(
            BoundExpression receiver, Expression.MemberAccess access, Expression.CallExpression call) {
        // The arguments of a Java method need not be script values (milestone 3 design 4.5).
        if (JavaMemberBinder.handles(receiver.type())) {
            return expressions.javaMembers().bindInstanceCall(receiver, access, call);
        }
        var declaredType = TypeSymbol.of(receiver.type());
        var functionField = functionFieldOf(declaredType, access);
        if (functionField != null) {
            context.recordField(access.nameSpan(), functionField, requireNonNull(declaredType), null);
            var read = new BoundExpression.FieldRead(receiver, functionField, access.span());
            return expressions.bindValueCall(read, (FunctionType) functionField.type(), access.name(), call);
        }
        var parameterTypes =
                declaredType == null ? List.<Type>of() : parameterTypesOf(receiver.type(), declaredType, access);
        var arguments = expressions.bindArgumentValues(call.arguments(), parameterTypes);
        if (declaredType != null) {
            return expressions.structs().bindMethodCall(receiver, declaredType, arguments, access, call);
        }
        return bindBuiltinMethodCall(receiver, arguments, access, call);
    }

    /// Returns the field of a function type that `access`, called, names in the struct `type`, which the call
    /// goes through (milestone 6 design 1.5); `null` when `type` is no struct or the name is not such a field.
    /// Fields and methods share one namespace (E0214), so the name is never also a method's.
    private static @Nullable FieldSymbol functionFieldOf(@Nullable TypeSymbol type, Expression.MemberAccess access) {
        if (!(type instanceof StructSymbol struct)) {
            return null;
        }
        var field = struct.field(access.name());
        return field != null && field.type() instanceof FunctionType ? field : null;
    }

    /// Binds the call of a method of a built-in type on `receiver`, with the bound `arguments`.
    private BoundExpression bindBuiltinMethodCall(
            BoundExpression receiver,
            List<BoundExpression> arguments,
            Expression.MemberAccess access,
            Expression.CallExpression call) {
        var member = resolveMethod(receiver, access);
        var checked = member == null
                ? null
                : expressions.checkArguments(member.name(), member.parameterTypes(), arguments, call.span());
        if (checked == null) {
            return new BoundExpression.ErrorExpression(call.span());
        }
        checked.addFirst(receiver);
        return new BoundExpression.BuiltinCall(requireNonNull(member), checked, call.span());
    }

    /// Returns the types of the parameters after `self` of the method of `type`, the type of `receiverType`, that
    /// `access` names, which give its arguments their expected types (milestone 4 design 3.4), or none if it names
    /// no method of known signature. A built-in struct's methods are those of design 6.1.
    private static List<Type> parameterTypesOf(Type receiverType, TypeSymbol type, Expression.MemberAccess access) {
        var vectorMethod = VectorOperators.method(receiverType, access.name());
        if (vectorMethod != null) {
            return vectorMethod.parameterTypes();
        }
        var method = type.method(access.name());
        if (method == null || !method.signatureKnown()) {
            return List.of();
        }
        var parameterTypes = method.parameterTypes();
        return parameterTypes.subList(1, parameterTypes.size());
    }

    /// Returns the field the place `receiver.name`, which is not a member of a global namespace, names, or `null`
    /// after reporting why it cannot be assigned (plan amendment 23, milestone 3 design 4.1): a field of a declared
    /// Java class named as the receiver, or of a value of a declared class type, can be, and so can a field of a
    /// struct value, if [AssignmentBinder] finds it in a variable (milestone 4 design 1.4); a constant or a
    /// function of a built-in type or namespace, a member of any other value, or nothing, cannot.
    @Nullable
    FieldTarget resolveFieldTarget(Expression.MemberAccess access) {
        if (events.handles(access)) {
            events.reportAssigned(access);
            return null;
        }
        var predeclared = predeclaredReceiver(access);
        if (predeclared != null) {
            if (!context.reportedUnavailable(predeclared, access.receiver().span())) {
                reportPredeclaredMemberAssigned(predeclared, access);
            }
            return null;
        }
        var declaredClass = expressions.globalPaths().declaredClass(access.receiver());
        if (declaredClass != null) {
            return javaFieldTarget(expressions.javaMembers().resolveStaticFieldTarget(declaredClass, access));
        }
        return resolveFieldOfValue(access);
    }

    /// Returns the field `receiver.name` names where the receiver is a value, or `null` after reporting why it
    /// cannot be assigned.
    private @Nullable FieldTarget resolveFieldOfValue(Expression.MemberAccess access) {
        var receiver = expressions.bindValue(access.receiver());
        context.recordValueMembers(access.nameSpan(), receiver.type());
        if (JavaMemberBinder.handles(receiver.type())) {
            return javaFieldTarget(expressions.javaMembers().resolveInstanceFieldTarget(receiver, access));
        }
        if (receiver.type() instanceof StructType type) {
            var field = expressions.structs().resolveField(type, access);
            return field == null ? null : new FieldTarget.StructField(receiver, field);
        }
        reportMemberOfValueAssigned(receiver, access);
        return null;
    }

    private static @Nullable FieldTarget javaFieldTarget(JavaMemberBinder.@Nullable JavaFieldPlace place) {
        return place == null ? null : new FieldTarget.JavaField(place);
    }

    /// Reports why a member of `receiver`, a value of a built-in or opaque type, cannot be assigned: it is a
    /// property or a method (E0107), or nothing (E0230).
    private void reportMemberOfValueAssigned(BoundExpression receiver, Expression.MemberAccess access) {
        if (receiver.type().isError()) {
            return;
        }
        if (BuiltinTable.member(receiver.type(), access.name()) == null
                && !(receiver.type() instanceof CollectionType type
                        && CollectionMember.lookup(type, access.name()) != null)) {
            context.report(
                    DiagnosticCode.MEMBER_NOT_FOUND,
                    access.nameSpan(),
                    receiver.type().displayName(),
                    access.name());
        } else {
            context.report(DiagnosticCode.ONLY_VARIABLE_ASSIGNABLE, access.span());
        }
    }

    private void reportPredeclaredMemberAssigned(PredeclaredName receiver, Expression.MemberAccess access) {
        if (BuiltinTable.constant(receiver.name(), access.name()) != null) {
            context.reportNotAssignable(access.span(), qualifiedName(access), "a constant");
        } else if (!BuiltinTable.namespaceFunction(receiver.name(), access.name())
                .isEmpty()) {
            context.reportNotAssignable(
                    access.span(), qualifiedName(access), PredeclaredNames.NameKind.FUNCTION.description());
        } else {
            context.report(DiagnosticCode.MEMBER_NOT_FOUND, access.nameSpan(), receiver.name(), access.name());
        }
    }

    /// Returns the method `access` names on `receiver`, or `null` after reporting that there is none or that it is a
    /// property, whose value cannot be called.
    private @Nullable BuiltinFunction resolveMethod(BoundExpression receiver, Expression.MemberAccess access) {
        var member = resolve(receiver, access);
        if (member != null && member.property()) {
            context.report(
                    DiagnosticCode.NOT_CALLABLE,
                    access.span(),
                    member.resultType().displayName());
            return null;
        }
        return member;
    }

    /// Returns the member `access` names on `receiver`, or `null` after reporting that there is none; an erroneous
    /// receiver gives `null` silently.
    private @Nullable BuiltinFunction resolve(BoundExpression receiver, Expression.MemberAccess access) {
        if (receiver.type().isError()) {
            return null;
        }
        var member = BuiltinTable.member(receiver.type(), access.name());
        if (member != null) {
            context.recordBuiltin(access.nameSpan(), access.name(), editorTypeOf(member));
        } else {
            context.report(
                    DiagnosticCode.MEMBER_NOT_FOUND,
                    access.nameSpan(),
                    receiver.type().displayName(),
                    access.name());
        }
        return member;
    }

    /// Returns the predeclared name the receiver of `access` is, if it is one that the script does not shadow.
    private @Nullable PredeclaredName predeclaredReceiver(Expression.MemberAccess access) {
        if (!(ExpressionBinder.withoutParentheses(access.receiver()) instanceof Expression.NameExpression name)) {
            return null;
        }
        if (context.scope().lookup(name.name()) != null) {
            return null;
        }
        var predeclared = PredeclaredNames.lookup(name.name());
        if (predeclared != null && context.isAvailable(predeclared)) {
            context.recordName(name.name(), name.span());
            context.recordPredeclaredMembers(access.nameSpan(), name.name());
        }
        return predeclared;
    }

    /// Binds a member of a predeclared type or namespace used as a value: one of its constants.
    private BoundExpression bindPredeclaredMember(PredeclaredName receiver, Expression.MemberAccess access) {
        var constant = BuiltinTable.constant(receiver.name(), access.name());
        if (constant != null) {
            var type = BuiltinTable.constantType(constant);
            context.recordBuiltin(access.nameSpan(), qualifiedName(access), type.displayName());
            return ConstantFolder.literalOf(constant, access.span());
        }
        if (CollectionBinder.namesFilled(receiver, access)
                || !BuiltinTable.namespaceFunction(receiver.name(), access.name())
                        .isEmpty()) {
            context.report(DiagnosticCode.FUNCTION_NOT_CALLED, access.nameSpan(), qualifiedName(access));
        } else {
            context.report(DiagnosticCode.MEMBER_NOT_FOUND, access.nameSpan(), receiver.name(), access.name());
        }
        return new BoundExpression.ErrorExpression(access.span());
    }

    /// Binds a call of a function of a namespace (`math.min(a, b)`), choosing its form by the argument types.
    private BoundExpression bindNamespaceCall(
            List<BuiltinFunction> forms, Expression.MemberAccess access, Expression.CallExpression call) {
        context.recordBuiltin(access.nameSpan(), qualifiedName(access), editorTypeOf(forms.getFirst()));
        var arguments = new ArrayList<BoundExpression>();
        for (var argument : call.arguments()) {
            arguments.add(expressions.bindValue(argument));
        }
        var form = selectForm(forms, arguments, access, call.span());
        var checked = form == null
                ? null
                : expressions.checkArguments(qualifiedName(access), form.parameterTypes(), arguments, call.span());
        return checked == null
                ? new BoundExpression.ErrorExpression(call.span())
                : new BoundExpression.BuiltinCall(requireNonNull(form), checked, call.span());
    }

    /// Returns the form of a function that takes `arguments`, or `null` after reporting that none does (E0238).
    /// With a single form, or a wrong argument count (every form of a function has the same), that form is returned
    /// for the arguments to be checked against it.
    private @Nullable BuiltinFunction selectForm(
            List<BuiltinFunction> forms,
            List<BoundExpression> arguments,
            Expression.MemberAccess access,
            SourceSpan span) {
        var first = forms.getFirst();
        if (forms.size() == 1 || arguments.size() != first.parameterTypes().size()) {
            return first;
        }
        var argumentTypes = new ArrayList<Type>();
        for (var argument : arguments) {
            if (argument.type().isError()) {
                return null;
            }
            argumentTypes.add(argument.type());
        }
        for (var form : forms) {
            if (form.parameterTypes().equals(argumentTypes)) {
                return form;
            }
        }
        var listed = new StringJoiner(", ");
        for (var type : argumentTypes) {
            listed.add("'" + type.displayName() + "'");
        }
        context.report(DiagnosticCode.NO_MATCHING_FORM, span, qualifiedName(access), listed.toString());
        return null;
    }

    /// Returns how an editor writes the type of `member`: the type of its value for a property, its function type
    /// for a method or a function.
    static String editorTypeOf(BuiltinFunction member) {
        return member.property()
                ? member.resultType().displayName()
                : new FunctionType(member.parameterTypes(), member.resultType()).displayName();
    }

    private static String qualifiedName(Expression.MemberAccess access) {
        return ExpressionBinder.withoutParentheses(access.receiver()) instanceof Expression.NameExpression name
                ? name.name() + "." + access.name()
                : access.name();
    }

    /// A field that an assignment may store into.
    sealed interface FieldTarget {

        /// A field of a Java object or class (milestone 3 design 4.1).
        record JavaField(JavaMemberBinder.JavaFieldPlace place) implements FieldTarget {}

        /// A field of the struct value `receiver`.
        record StructField(BoundExpression receiver, FieldSymbol field) implements FieldTarget {}
    }
}
