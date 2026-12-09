package be.imgn.script.internal.semantics;

import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.semantics.LocalVariable.LocalKind;
import be.imgn.script.internal.semantics.PredeclaredNames.NameKind;
import be.imgn.script.internal.syntax.Expression;
import be.imgn.script.internal.syntax.SourceSpan;
import be.imgn.script.internal.syntax.Statement;
import org.jspecify.annotations.Nullable;

/// Binds assignments and compound assignments (design 3.3): the assignable places are a `var` local, a `var` module
/// variable and a global variable that is not read-only (design 3.2), and the value must have the variable's type.
final class AssignmentBinder {

    private final BindingContext context;
    private final ExpressionBinder expressions;

    AssignmentBinder(BindingContext context, ExpressionBinder expressions) {
        this.context = context;
        this.expressions = expressions;
    }

    BoundStatement bind(Statement.Assignment assignment) {
        var value = expressions.bindValue(assignment.value());
        var target = resolveTarget(assignment.target());
        var binaryOperator = assignment.operator().binaryOperator();
        if (target == null) {
            return new BoundStatement.ExpressionStatement(
                    new BoundExpression.ErrorExpression(assignment.span()), assignment.span());
        }
        var targetType = target.type();
        if (binaryOperator == null) {
            return target.store(context.requireType(value, targetType), assignment.span());
        }
        var operator = targetType.isError() || value.type().isError()
                ? null
                : OperatorTable.resolveBinary(binaryOperator, targetType, value.type());
        var resultFits = operator != null && operator.resultType() == targetType;
        if (!resultFits && !targetType.isError() && !value.type().isError()) {
            context.report(
                    DiagnosticCode.BINARY_OPERATOR_TYPE_MISMATCH,
                    assignment.operatorSpan(),
                    assignment.operator().text(),
                    targetType.displayName(),
                    value.type().displayName());
        }
        if (operator == null || !resultFits) {
            return target.store(new BoundExpression.ErrorExpression(value.span()), assignment.span());
        }
        return target.compoundStore(operator.operator(), value, assignment.operatorSpan(), assignment.span());
    }

    /// Returns the variable `target` names if it can be assigned, or `null` after reporting why it cannot. The parser
    /// keeps only assignments whose target is a path: a name, or names separated by `.` (design 3.2).
    private @Nullable AssignmentTarget resolveTarget(Expression target) {
        return switch (target) {
            case Expression.NameExpression name -> resolveNameTarget(name);
            case Expression.MemberAccess access -> resolveMemberTarget(access);
            default -> throw new IllegalStateException("the parser kept an assignment to " + target);
        };
    }

    /// Returns the variable the place `receiver.name` names if it can be assigned: a global variable of a namespace
    /// (plan amendment 23). Anything else is reported.
    private @Nullable AssignmentTarget resolveMemberTarget(Expression.MemberAccess access) {
        var globalPaths = expressions.globalPaths();
        var namespace = globalPaths.namespacePath(access.receiver());
        if (namespace == null) {
            expressions.members().reportNotAssignable(access);
            return null;
        }
        var place = globalPaths.resolveMemberTarget(namespace, access);
        return place == null ? null : new GlobalTarget(place);
    }

    /// Returns the variable the name `target` names if it can be assigned: a local, a module variable or a global
    /// variable, looked up in that order (design 3.1).
    private @Nullable AssignmentTarget resolveNameTarget(Expression.NameExpression target) {
        var symbol = context.scope().lookup(target.name());
        if (symbol instanceof LocalVariable variable) {
            return resolveLocal(variable, target);
        }
        if (symbol instanceof ModuleVariableSymbol variable) {
            return resolveModuleVariable(variable, target);
        }
        var globalPaths = expressions.globalPaths();
        if (context.reachesGlobalScope(target.name()) && globalPaths.names(target.name())) {
            var place = globalPaths.resolveTarget(target.name(), target.span());
            return place == null ? null : new GlobalTarget(place);
        }
        reportNotAVariable(symbol, target);
        return null;
    }

    /// A local can be assigned if it is a `var`.
    private @Nullable AssignmentTarget resolveLocal(LocalVariable variable, Expression.NameExpression target) {
        if (variable.kind() == LocalKind.VAR || variable.type().isError()) {
            return new LocalTarget(variable);
        }
        context.report(
                DiagnosticCode.NOT_ASSIGNABLE,
                target.span(),
                target.name(),
                variable.kind().description());
        return null;
    }

    /// A module variable can be assigned if it is a `var`, and, in top-level code, after its declaration.
    private @Nullable AssignmentTarget resolveModuleVariable(
            ModuleVariableSymbol variable, Expression.NameExpression target) {
        if (context.isUsedBeforeDeclaration(target.span(), variable.declarationSpan())) {
            context.report(DiagnosticCode.USED_BEFORE_DECLARATION, target.span(), target.name());
            return null;
        }
        if (variable.mutable() || variable.type().isError()) {
            return new ModuleVariableTarget(variable);
        }
        context.report(DiagnosticCode.NOT_ASSIGNABLE, target.span(), target.name(), LocalKind.LET.description());
        return null;
    }

    /// Reports why a name that is not a variable cannot be assigned: it is a constant, a function, a predeclared name,
    /// or unknown. An erroneous constant was reported already.
    private void reportNotAVariable(@Nullable Symbol symbol, Expression.NameExpression target) {
        var predeclared = PredeclaredNames.lookup(target.name());
        if (symbol instanceof ConstantSymbol constant) {
            if (!constant.type().isError()) {
                context.report(DiagnosticCode.NOT_ASSIGNABLE, target.span(), target.name(), "a constant");
            }
        } else if (symbol instanceof FunctionSymbol) {
            context.report(
                    DiagnosticCode.NOT_ASSIGNABLE, target.span(), target.name(), NameKind.FUNCTION.description());
        } else if (predeclared == null) {
            context.report(DiagnosticCode.UNKNOWN_NAME, target.span(), target.name());
        } else if (!predeclared.available()) {
            context.report(DiagnosticCode.NOT_SUPPORTED_YET, target.span(), target.name());
        } else if (predeclared.kind() == NameKind.FUNCTION) {
            context.report(
                    DiagnosticCode.NOT_ASSIGNABLE, target.span(), target.name(), NameKind.FUNCTION.description());
        } else {
            context.report(
                    DiagnosticCode.NOT_A_VALUE,
                    target.span(),
                    target.name(),
                    predeclared.kind().description());
        }
    }

    /// A variable that an assignment stores into, and the statements that store into it.
    private sealed interface AssignmentTarget {

        Type type();

        /// Returns `variable = value;`.
        BoundStatement store(BoundExpression value, SourceSpan span);

        /// Returns `variable op= value;`.
        BoundStatement compoundStore(
                BoundBinaryOperator operator, BoundExpression value, SourceSpan operatorSpan, SourceSpan span);
    }

    private record LocalTarget(LocalVariable variable) implements AssignmentTarget {

        @Override
        public Type type() {
            return variable.type();
        }

        @Override
        public BoundStatement store(BoundExpression value, SourceSpan span) {
            return new BoundStatement.Assignment(variable, value, span);
        }

        @Override
        public BoundStatement compoundStore(
                BoundBinaryOperator operator, BoundExpression value, SourceSpan operatorSpan, SourceSpan span) {
            return new BoundStatement.CompoundAssignment(variable, operator, value, operatorSpan, span);
        }
    }

    private record GlobalTarget(GlobalPathResolver.GlobalPlace place) implements AssignmentTarget {

        @Override
        public Type type() {
            return place.signature().type();
        }

        @Override
        public BoundStatement store(BoundExpression value, SourceSpan span) {
            return new BoundStatement.GlobalVariableAssignment(place.path(), place.signature(), value, span);
        }

        @Override
        public BoundStatement compoundStore(
                BoundBinaryOperator operator, BoundExpression value, SourceSpan operatorSpan, SourceSpan span) {
            return new BoundStatement.GlobalVariableCompoundAssignment(
                    place.path(), place.signature(), operator, value, operatorSpan, span);
        }
    }

    private record ModuleVariableTarget(ModuleVariableSymbol variable) implements AssignmentTarget {

        @Override
        public Type type() {
            return variable.type();
        }

        @Override
        public BoundStatement store(BoundExpression value, SourceSpan span) {
            return new BoundStatement.ModuleVariableAssignment(variable, value, span);
        }

        @Override
        public BoundStatement compoundStore(
                BoundBinaryOperator operator, BoundExpression value, SourceSpan operatorSpan, SourceSpan span) {
            return new BoundStatement.ModuleVariableCompoundAssignment(variable, operator, value, operatorSpan, span);
        }
    }
}
