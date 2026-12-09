package be.imgn.script.internal.semantics;

import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.semantics.LocalVariable.LocalKind;
import be.imgn.script.internal.semantics.PredeclaredNames.NameKind;
import be.imgn.script.internal.syntax.Expression;
import be.imgn.script.internal.syntax.Statement;
import org.jspecify.annotations.Nullable;

/// Binds assignments and compound assignments (design 3.3): the only assignable place is a `var` local, and the value
/// must have the variable's type.
final class AssignmentBinder {

    private final BindingContext context;
    private final ExpressionBinder expressions;

    AssignmentBinder(BindingContext context, ExpressionBinder expressions) {
        this.context = context;
        this.expressions = expressions;
    }

    BoundStatement bind(Statement.Assignment assignment) {
        // The parser accepts only a name as the target of an assignment it keeps.
        var target = (Expression.NameExpression) assignment.target();
        var value = expressions.bindValue(assignment.value());
        var variable = resolveTarget(target);
        var binaryOperator = assignment.operator().binaryOperator();
        if (variable == null) {
            return new BoundStatement.ExpressionStatement(
                    new BoundExpression.ErrorExpression(assignment.span()), assignment.span());
        }
        if (binaryOperator == null) {
            var checkedValue = context.requireType(value, variable.type());
            return new BoundStatement.Assignment(variable, checkedValue, assignment.span());
        }
        var operator = variable.type().isError() || value.type().isError()
                ? null
                : OperatorTable.resolveBinary(binaryOperator, variable.type(), value.type());
        var resultFits = operator != null && operator.resultType() == variable.type();
        if (!resultFits && !variable.type().isError() && !value.type().isError()) {
            context.report(
                    DiagnosticCode.BINARY_OPERATOR_TYPE_MISMATCH,
                    assignment.operatorSpan(),
                    assignment.operator().text(),
                    variable.type().displayName(),
                    value.type().displayName());
        }
        if (operator == null || !resultFits) {
            return new BoundStatement.Assignment(
                    variable, new BoundExpression.ErrorExpression(value.span()), assignment.span());
        }
        return new BoundStatement.CompoundAssignment(
                variable, operator.operator(), value, assignment.operatorSpan(), assignment.span());
    }

    /// Returns the variable `target` names if it can be assigned, or `null` after reporting why it cannot.
    private @Nullable LocalVariable resolveTarget(Expression.NameExpression target) {
        var symbol = context.scope().lookup(target.name());
        if (symbol instanceof LocalVariable variable) {
            if (variable.kind() == LocalKind.VAR || variable.type().isError()) {
                return variable;
            }
            context.report(
                    DiagnosticCode.NOT_ASSIGNABLE,
                    target.span(),
                    target.name(),
                    variable.kind().description());
            return null;
        }
        if (symbol instanceof ConstantSymbol constant) {
            if (!constant.type().isError()) {
                context.report(DiagnosticCode.NOT_ASSIGNABLE, target.span(), target.name(), "a constant");
            }
            return null;
        }
        var predeclared = PredeclaredNames.lookup(target.name());
        if (symbol instanceof FunctionSymbol) {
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
        return null;
    }
}
