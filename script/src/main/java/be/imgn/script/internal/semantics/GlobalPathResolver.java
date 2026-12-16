package be.imgn.script.internal.semantics;

import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.java.DeclaredClass;
import be.imgn.script.internal.semantics.PredeclaredNames.NameKind;
import be.imgn.script.internal.syntax.Expression;
import be.imgn.script.internal.syntax.SourceSpan;
import be.imgn.script.internal.vm.Signature.ClassSignature;
import be.imgn.script.internal.vm.Signature.ConstantSignature;
import be.imgn.script.internal.vm.Signature.FunctionSignature;
import be.imgn.script.internal.vm.Signature.HostArraySignature;
import be.imgn.script.internal.vm.Signature.PublishedSignature;
import be.imgn.script.internal.vm.Signature.ScriptFunctionSignature;
import be.imgn.script.internal.vm.Signature.StructSignature;
import be.imgn.script.internal.vm.Signature.VariableSignature;
import java.util.ArrayDeque;
import org.jspecify.annotations.Nullable;

/// Resolves the paths of the global scope (design 3.1): a name the module does not define, or a member access whose
/// receiver is a global namespace, such as `character.current.MOD`, where `character` and `character.current` are
/// namespaces and `MOD` a variable.
///
/// A global variable binds to a read of its cell, a global constant to the literal of its value, and the call of
/// a host function to a call through its call site; a host function must be called (E0207), a namespace is not a
/// value (E0231), and an unknown member of a namespace is reported with the namespace's path (E0230). A declared
/// Java class (milestone 3 design 1.4) is not a value either (E0231) and cannot be assigned (E0216); its static
/// members are bound by [JavaMemberBinder]. A host array (milestone 5 design 6.3) binds to a read of the VM's
/// storage of it, whose elements are places, and cannot be assigned as a whole (E0286). Every definition resolved is
/// recorded as a dependency of the module
/// (design 4.2), except the engine's, which cannot change.
final class GlobalPathResolver {

    private static final String CONSTANT_DESCRIPTION = "a constant";
    private static final String CLASS_DESCRIPTION = "a class";

    private static final String STRUCT_DESCRIPTION = "a struct";

    private final BindingContext context;
    private final ExpressionBinder expressions;

    GlobalPathResolver(BindingContext context, ExpressionBinder expressions) {
        this.context = context;
        this.expressions = expressions;
    }

    /// Returns whether `path` is a definition or a namespace of the global scope.
    boolean names(String path) {
        return context.isGlobalPath(path);
    }

    /// Returns the global namespace that `expression` names, as a path, or `null` if it names none: a name that
    /// reaches the global scope followed by members, each a namespace. It walks the members with loops rather than
    /// by recursion, so that a long chain of members costs no stack, and builds the path only when the first name
    /// is a namespace.
    @Nullable
    String namespacePath(Expression expression) {
        var root = ExpressionBinder.withoutParentheses(expression);
        while (root instanceof Expression.MemberAccess access) {
            root = ExpressionBinder.withoutParentheses(access.receiver());
        }
        if (!(root instanceof Expression.NameExpression name)
                || !context.reachesGlobalScope(name.name())
                || !context.isGlobalNamespace(name.name())) {
            return null;
        }
        var members = new ArrayDeque<Expression.MemberAccess>();
        for (var current = ExpressionBinder.withoutParentheses(expression);
                current instanceof Expression.MemberAccess access;
                current = ExpressionBinder.withoutParentheses(access.receiver())) {
            members.push(access);
        }
        var path = name.name();
        context.recordNamespace(name.span(), path);
        for (var member : members) {
            context.recordNamespaceMembers(member.nameSpan(), path);
            path = path + "." + member.name();
            if (!context.isGlobalNamespace(path)) {
                return null;
            }
            context.recordNamespace(member.nameSpan(), path);
        }
        return path;
    }

    /// Returns the declared Java class that `receiver` names, or `null` if it names none: a name that reaches the
    /// global scope and is a class there (milestone 3 design 1.4), so that a local of that name hides it.
    @Nullable
    DeclaredClass declaredClass(Expression receiver) {
        if (!(ExpressionBinder.withoutParentheses(receiver) instanceof Expression.NameExpression name)) {
            return null;
        }
        var declaredClass = context.reachesGlobalScope(name.name()) ? context.globalClass(name.name()) : null;
        if (declaredClass != null) {
            context.recordJavaClass(name.span(), declaredClass);
        }
        return declaredClass;
    }

    /// Binds the global definition or namespace `path`, which [#names(String)], used as a value.
    BoundExpression bindPath(String path, SourceSpan span) {
        var definition = context.resolveGlobal(path, span);
        if (definition == null) {
            context.report(DiagnosticCode.NOT_A_VALUE, span, path, NameKind.NAMESPACE.description());
            return new BoundExpression.ErrorExpression(span);
        }
        return switch (definition.signature()) {
            case VariableSignature variable -> new BoundExpression.GlobalVariableRead(path, variable, span);
            case HostArraySignature hostArray -> new BoundExpression.HostArrayRead(path, hostArray, span);
            case ConstantSignature constant -> ConstantFolder.literalOf(constant.value(), span);
            case FunctionSignature _ -> {
                context.report(DiagnosticCode.FUNCTION_NOT_CALLED, span, path);
                yield new BoundExpression.ErrorExpression(span);
            }
            case ClassSignature _ -> {
                context.report(DiagnosticCode.NOT_A_VALUE, span, path, CLASS_DESCRIPTION);
                yield new BoundExpression.ErrorExpression(span);
            }
            case StructSignature _ -> {
                context.report(DiagnosticCode.NOT_A_VALUE, span, path, STRUCT_DESCRIPTION);
                yield new BoundExpression.ErrorExpression(span);
            }
            case ScriptFunctionSignature _, PublishedSignature _ -> throw publicationReached(path);
        };
    }

    /// Binds `namespace.name` used as a value, where `namespace` is the receiver's path.
    BoundExpression bindMember(String namespace, Expression.MemberAccess access) {
        context.recordNamespaceMembers(access.nameSpan(), namespace);
        var path = namespace + "." + access.name();
        if (!names(path)) {
            context.report(DiagnosticCode.MEMBER_NOT_FOUND, access.nameSpan(), namespace, access.name());
            return new BoundExpression.ErrorExpression(access.span());
        }
        return bindPath(path, access.span());
    }

    /// Binds the call of the global definition `path`, which `callee` names: the call of a host function, whose
    /// arguments must be assignable to its parameter types (design 3.3). Calling a variable, a constant or a
    /// namespace, or an unknown member of a namespace, is reported as for any value that cannot be called.
    BoundExpression bindCall(String path, Expression callee, Expression.CallExpression call) {
        var definition = names(path) ? context.resolveGlobal(path, callee.span()) : null;
        if (definition == null || !(definition.signature() instanceof FunctionSignature signature)) {
            return expressions.bindCallOfValue(callee, call);
        }
        var arguments = expressions.convertCallbacks(
                expressions.bindArgumentValues(call.arguments(), signature.parameterTypes()),
                signature.parameterTypes());
        var checked = expressions.checkArguments(path, signature.parameterTypes(), arguments, call.span());
        return checked == null
                ? new BoundExpression.ErrorExpression(call.span())
                : new BoundExpression.HostFunctionCall(path, signature, checked, call.span());
    }

    /// Returns the global variable `path`, which [#names(String)], as the target of an assignment at `span`, or
    /// `null` after reporting why it cannot be assigned (design 3.2, plan amendment 23).
    @Nullable
    GlobalPlace resolveTarget(String path, SourceSpan span) {
        var definition = context.resolveGlobal(path, span);
        if (definition == null) {
            context.report(DiagnosticCode.NOT_A_VALUE, span, path, NameKind.NAMESPACE.description());
            return null;
        }
        switch (definition.signature()) {
            case VariableSignature variable
            when !variable.readOnly() -> {
                return new GlobalPlace(path, variable);
            }
            case VariableSignature _ -> context.reportReadOnly(span, path);
            case ConstantSignature _ -> context.reportNotAssignable(span, path, CONSTANT_DESCRIPTION);
            case FunctionSignature _ -> context.reportNotAssignable(span, path, NameKind.FUNCTION.description());
            case ClassSignature _ -> context.reportNotAssignable(span, path, CLASS_DESCRIPTION);
            case StructSignature _ -> context.reportNotAssignable(span, path, STRUCT_DESCRIPTION);
            case HostArraySignature _ -> context.report(DiagnosticCode.HOST_ARRAY_ASSIGNED, span, path);
            case ScriptFunctionSignature _, PublishedSignature _ -> throw publicationReached(path);
        }
        return null;
    }

    /// Returns the global variable `namespace.name` as the target of the assignment to `access`, or `null` after
    /// reporting why it cannot be assigned.
    @Nullable
    GlobalPlace resolveMemberTarget(String namespace, Expression.MemberAccess access) {
        context.recordNamespaceMembers(access.nameSpan(), namespace);
        var path = namespace + "." + access.name();
        if (!names(path)) {
            context.report(DiagnosticCode.MEMBER_NOT_FOUND, access.nameSpan(), namespace, access.name());
            return null;
        }
        return resolveTarget(path, access.span());
    }

    /// Returns the exception for `path`, a module's publication, reaching this resolver: the outermost scope binds
    /// each publication as a symbol ([PublishedNames]), and its one-segment path is never a namespace's member.
    private static IllegalStateException publicationReached(String path) {
        return new IllegalStateException("the publication '" + path + "' is bound through its symbol");
    }

    /// A global variable that scripts may assign.
    ///
    /// @param path its path
    /// @param signature its signature, not read-only
    record GlobalPlace(String path, VariableSignature signature) {}
}
