package be.imgn.script.internal.semantics;

import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.syntax.Expression;
import be.imgn.script.internal.syntax.ModuleSyntax;
import be.imgn.script.internal.syntax.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/// Resolves names and checks types, turning the syntax tree of a module into its bound tree.
///
/// One mistake gives one diagnostic: an expression with an error has the error type, and no diagnostic is ever
/// reported about an expression of the error type (as an operand, a printed value, a callee or a statement).
public final class Checker {

    /// The name of the one built-in function of milestone 0.
    private static final String PRINT_FUNCTION_NAME = "print";

    private static final Set<ScriptType> PRINTABLE_TYPES =
            Set.of(BuiltinType.I32, BuiltinType.F32, BuiltinType.BOOL, BuiltinType.STRING);

    private final DiagnosticBag diagnostics;

    private Checker(DiagnosticBag diagnostics) {
        this.diagnostics = diagnostics;
    }

    /// Checks `module` and returns its bound tree; problems are reported to `diagnostics`.
    public static BoundModule check(ModuleSyntax module, String moduleName, DiagnosticBag diagnostics) {
        var checker = new Checker(diagnostics);
        var statements = new ArrayList<BoundStatement>();
        for (var statement : module.statements()) {
            statements.add(checker.bindStatement(statement));
        }
        return new BoundModule(moduleName, module.source(), statements);
    }

    private BoundStatement bindStatement(Statement statement) {
        return switch (statement) {
            case Statement.ExpressionStatement expressionStatement -> bindExpressionStatement(expressionStatement);
        };
    }

    private BoundStatement bindExpressionStatement(Statement.ExpressionStatement statement) {
        var expression = bindExpression(statement.expression());
        var isCall = expression instanceof BoundExpression.Print;
        if (!isCall && !expression.type().isError()) {
            diagnostics.report(DiagnosticCode.UNUSED_EXPRESSION, expression.span());
        }
        return new BoundStatement.ExpressionStatement(expression, statement.span());
    }

    private BoundExpression bindExpression(Expression expression) {
        return switch (expression) {
            case Expression.IntegerLiteral literal ->
                new BoundExpression.IntegerLiteral(literal.value(), literal.span());
            case Expression.FloatLiteral literal -> new BoundExpression.FloatLiteral(literal.value(), literal.span());
            case Expression.BooleanLiteral literal ->
                new BoundExpression.BooleanLiteral(literal.value(), literal.span());
            case Expression.StringLiteral literal -> new BoundExpression.StringLiteral(literal.value(), literal.span());
            case Expression.NameExpression name -> bindNameAsValue(name);
            case Expression.ParenthesizedExpression parenthesized -> bindExpression(parenthesized.inner());
            case Expression.UnaryExpression unary -> bindUnary(unary);
            case Expression.BinaryExpression binary -> bindBinary(binary);
            case Expression.CallExpression call -> bindCall(call);
            case Expression.ErrorExpression error -> new BoundExpression.ErrorExpression(error.span());
        };
    }

    /// Binds a name used as a value. Milestone 0 has no variables: the only known name is `print`, which must be
    /// called.
    private BoundExpression bindNameAsValue(Expression.NameExpression name) {
        if (name.name().equals(PRINT_FUNCTION_NAME)) {
            diagnostics.report(DiagnosticCode.PRINT_NOT_CALLED, name.span());
        } else {
            diagnostics.report(DiagnosticCode.UNKNOWN_NAME, name.span(), name.name());
        }
        return new BoundExpression.ErrorExpression(name.span());
    }

    private BoundExpression bindUnary(Expression.UnaryExpression unary) {
        var operand = bindExpression(unary.operand());
        if (operand.type().isError()) {
            return new BoundExpression.ErrorExpression(unary.span());
        }
        var resolution = OperatorTable.resolveUnary(unary.operator(), operand.type());
        if (resolution == null) {
            diagnostics.report(
                    DiagnosticCode.UNARY_OPERATOR_TYPE_MISMATCH,
                    unary.span(),
                    unary.operator().text(),
                    operand.type().displayName());
            return new BoundExpression.ErrorExpression(unary.span());
        }
        return new BoundExpression.Unary(
                resolution.operator(), operand, resolution.resultType(), unary.operatorSpan(), unary.span());
    }

    private BoundExpression bindBinary(Expression.BinaryExpression binary) {
        var left = bindExpression(binary.left());
        var right = bindExpression(binary.right());
        if (left.type().isError() || right.type().isError()) {
            return new BoundExpression.ErrorExpression(binary.span());
        }
        var resolution = OperatorTable.resolveBinary(binary.operator(), left.type(), right.type());
        if (resolution == null) {
            diagnostics.report(
                    DiagnosticCode.BINARY_OPERATOR_TYPE_MISMATCH,
                    binary.span(),
                    binary.operator().text(),
                    left.type().displayName(),
                    right.type().displayName());
            return new BoundExpression.ErrorExpression(binary.span());
        }
        return new BoundExpression.Binary(
                resolution.operator(), left, right, resolution.resultType(), binary.operatorSpan(), binary.span());
    }

    private BoundExpression bindCall(Expression.CallExpression call) {
        var callee = withoutParentheses(call.callee());
        if (callee instanceof Expression.NameExpression name && name.name().equals(PRINT_FUNCTION_NAME)) {
            return bindPrint(call);
        }
        var boundCallee = bindExpression(callee);
        bindArguments(call.arguments());
        if (!boundCallee.type().isError()) {
            diagnostics.report(
                    DiagnosticCode.NOT_CALLABLE,
                    callee.span(),
                    boundCallee.type().displayName());
        }
        // The arguments are bound for their own diagnostics only: the call has no value.
        return new BoundExpression.ErrorExpression(call.span());
    }

    private BoundExpression bindPrint(Expression.CallExpression call) {
        var arguments = bindArguments(call.arguments());
        if (arguments.size() != 1) {
            diagnostics.report(DiagnosticCode.PRINT_ARGUMENT_COUNT, call.span(), arguments.size());
            return new BoundExpression.ErrorExpression(call.span());
        }
        var argument = arguments.getFirst();
        if (argument.type().isError()) {
            return new BoundExpression.ErrorExpression(call.span());
        }
        if (!PRINTABLE_TYPES.contains(argument.type())) {
            diagnostics.report(
                    DiagnosticCode.UNPRINTABLE_TYPE,
                    argument.span(),
                    argument.type().displayName());
            return new BoundExpression.ErrorExpression(call.span());
        }
        return new BoundExpression.Print(argument, call.span());
    }

    private List<BoundExpression> bindArguments(List<Expression> arguments) {
        return arguments.stream().map(this::bindExpression).toList();
    }

    private static Expression withoutParentheses(Expression expression) {
        var current = expression;
        while (current instanceof Expression.ParenthesizedExpression parenthesized) {
            current = parenthesized.inner();
        }
        return current;
    }
}
