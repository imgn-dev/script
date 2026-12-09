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
/// `s.length`). A reserved name of a later milestone as the receiver is reported as such, before any member is looked
/// up.
final class MemberResolver {

    private final BindingContext context;
    private final ExpressionBinder expressions;

    MemberResolver(BindingContext context, ExpressionBinder expressions) {
        this.context = context;
        this.expressions = expressions;
    }

    /// Binds `receiver.name` used as a value: a constant of a built-in type, a member of a global namespace, or a
    /// property of a value.
    BoundExpression bindValue(Expression.MemberAccess access) {
        var predeclared = predeclaredReceiver(access);
        if (predeclared != null) {
            return bindPredeclaredMember(predeclared, access);
        }
        var namespace = expressions.globalPaths().namespacePath(access.receiver());
        if (namespace != null) {
            return expressions.globalPaths().bindMember(namespace, access);
        }
        var receiver = expressions.bindValue(access.receiver());
        var member = resolve(receiver, access);
        if (member != null && !member.property()) {
            context.report(DiagnosticCode.FUNCTION_NOT_CALLED, access.nameSpan(), access.name());
            member = null;
        }
        return member == null
                ? new BoundExpression.ErrorExpression(access.span())
                : new BoundExpression.BuiltinCall(member, List.of(receiver), access.span());
    }

    /// Binds `receiver.name(arguments)`: a call of a function of a namespace, built-in or global, or of a method of a
    /// value. Calling anything else is reported as the call of a value that cannot be called.
    BoundExpression bindCall(Expression.MemberAccess access, Expression.CallExpression call) {
        var predeclared = predeclaredReceiver(access);
        if (predeclared != null) {
            var forms = predeclared.available()
                    ? BuiltinTable.namespaceFunction(predeclared.name(), access.name())
                    : List.<BuiltinFunction>of();
            return forms.isEmpty() ? expressions.bindCallOfValue(access, call) : bindNamespaceCall(forms, access, call);
        }
        var namespace = expressions.globalPaths().namespacePath(access.receiver());
        if (namespace != null) {
            return expressions.globalPaths().bindCall(namespace + "." + access.name(), access, call);
        }
        var receiver = expressions.bindValue(access.receiver());
        var arguments = new ArrayList<BoundExpression>();
        for (var argument : call.arguments()) {
            arguments.add(expressions.bindValue(argument));
        }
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

    /// Reports why `receiver.name`, which is not a member of a global namespace, cannot be assigned (plan amendment
    /// 23): it is a constant or a function of a built-in type or namespace, a member of a value, or nothing.
    void reportNotAssignable(Expression.MemberAccess access) {
        var predeclared = predeclaredReceiver(access);
        if (predeclared != null) {
            reportPredeclaredMemberAssigned(predeclared, access);
            return;
        }
        var receiver = expressions.bindValue(access.receiver());
        if (receiver.type().isError()) {
            return;
        }
        if (BuiltinTable.member(receiver.type(), access.name()) == null) {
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
        if (!receiver.available()) {
            context.report(DiagnosticCode.NOT_SUPPORTED_YET, access.receiver().span(), receiver.name());
        } else if (BuiltinTable.constant(receiver.name(), access.name()) != null) {
            context.report(DiagnosticCode.NOT_ASSIGNABLE, access.span(), qualifiedName(access), "a constant");
        } else if (!BuiltinTable.namespaceFunction(receiver.name(), access.name())
                .isEmpty()) {
            context.report(
                    DiagnosticCode.NOT_ASSIGNABLE,
                    access.span(),
                    qualifiedName(access),
                    PredeclaredNames.NameKind.FUNCTION.description());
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
        if (member == null) {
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
        return PredeclaredNames.lookup(name.name());
    }

    /// Binds a member of a predeclared type or namespace used as a value: one of its constants.
    private BoundExpression bindPredeclaredMember(PredeclaredName receiver, Expression.MemberAccess access) {
        if (!receiver.available()) {
            context.report(DiagnosticCode.NOT_SUPPORTED_YET, access.receiver().span(), receiver.name());
            return new BoundExpression.ErrorExpression(access.span());
        }
        var constant = BuiltinTable.constant(receiver.name(), access.name());
        if (constant != null) {
            return ConstantFolder.literalOf(constant, access.span());
        }
        if (!BuiltinTable.namespaceFunction(receiver.name(), access.name()).isEmpty()) {
            context.report(DiagnosticCode.FUNCTION_NOT_CALLED, access.nameSpan(), qualifiedName(access));
        } else {
            context.report(DiagnosticCode.MEMBER_NOT_FOUND, access.nameSpan(), receiver.name(), access.name());
        }
        return new BoundExpression.ErrorExpression(access.span());
    }

    /// Binds a call of a function of a namespace (`math.min(a, b)`), choosing its form by the argument types.
    private BoundExpression bindNamespaceCall(
            List<BuiltinFunction> forms, Expression.MemberAccess access, Expression.CallExpression call) {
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

    private static String qualifiedName(Expression.MemberAccess access) {
        return ExpressionBinder.withoutParentheses(access.receiver()) instanceof Expression.NameExpression name
                ? name.name() + "." + access.name()
                : access.name();
    }
}
