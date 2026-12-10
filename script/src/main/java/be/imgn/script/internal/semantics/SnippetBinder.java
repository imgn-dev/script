package be.imgn.script.internal.semantics;

import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.syntax.Expression;
import be.imgn.script.internal.syntax.SnippetSyntax;
import be.imgn.script.internal.syntax.SourceSpan;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

/// Binds a snippet (milestone 2 design 6.1) as a block in the global scope, and checks its result against the
/// expected one.
///
/// The block is bound in a scope of its own under the empty module scope, so that its `let`, `var` and `const`
/// declare locals and block constants, never module variables; no function encloses it, so `return` is an error.
final class SnippetBinder {

    private final BindingContext context;
    private final StatementBinder statements;

    SnippetBinder(BindingContext context) {
        this.context = context;
        // A snippet declares no type: the `Option` and `Result` types it forms are measured from the start.
        context.types().checkLimitsWith(new TypeContainment(context, List.of(), new HashSet<>()));
        this.statements = new ExpressionBinder(context).statements();
    }

    BoundSnippet bind(SnippetSyntax snippet, ExpectedResult expected) {
        var result = switch (expected) {
            case ExpectedResult.Exactly(var type)
            when type == BuiltinType.UNIT ->
                new Result(statements.bindStatementBlock(snippet.body()), BuiltinType.UNIT);
            case ExpectedResult.Exactly(var type) -> bindTyped(snippet, type);
            case ExpectedResult.Any _ -> bindUntyped(snippet);
        };
        var roots = List.<BoundStatement>of(new BoundStatement.BlockStatement(result.body()));
        UnreadResultWarning.check(roots, context);
        var patterns = context.analysePatterns(roots);
        return new BoundSnippet(snippet.source(), result.body(), result.type(), context.dependencies(), patterns);
    }

    /// Binds a snippet that must end with a trailing expression of a type assignable to `type` (milestone 3 design
    /// 3.2), as a block used as a value.
    private Result bindTyped(SnippetSyntax snippet, Type type) {
        var body = statements.bindValueBlock(snippet.body());
        var value = body.value();
        var trailing = snippet.body().trailingExpression();
        if (value == null || trailing == null || value.type() == BuiltinType.UNIT) {
            var end = SourceSpan.emptyAt(snippet.body().span().end());
            context.report(DiagnosticCode.SNIPPET_WITHOUT_VALUE, end, type.displayName());
        } else if (!value.type().isError() && !Assignability.isAssignable(value.type(), type)) {
            context.report(
                    DiagnosticCode.SNIPPET_RESULT_TYPE_MISMATCH,
                    trailing.span(),
                    type.displayName(),
                    value.type().displayName());
        }
        return new Result(body, type);
    }

    /// Binds a snippet with no stated type: a trailing expression with a value gives the result, whatever its type,
    /// except a compound value, which the host cannot receive (E0279, milestone 4 design 8.3). An `if` without
    /// `else` has no value, so it is bound as a statement, as in a block used as a statement.
    private Result bindUntyped(SnippetSyntax snippet) {
        var trailing = snippet.body().trailingExpression();
        var hasNoValue = trailing == null
                || (ExpressionBinder.withoutParentheses(trailing) instanceof Expression.IfExpression ifExpression
                        && ifExpression.elseBlock() == null);
        if (hasNoValue) {
            return new Result(statements.bindStatementBlock(snippet.body()), BuiltinType.UNIT);
        }
        var body = statements.bindValueBlock(snippet.body());
        var value = body.value();
        if (value != null) {
            checkReturnable(value);
        }
        if (value == null || (value.type() != BuiltinType.UNIT && value.type() != NeverType.NEVER)) {
            return new Result(body, ExpressionBinder.valueType(body));
        }
        // A trailing call without a value, or a block or `if` without one, runs as the snippet's last statement; so
        // does a trailing value that never completes.
        var bodyStatements = new ArrayList<>(body.statements());
        bodyStatements.add(new BoundStatement.ExpressionStatement(value, value.span()));
        var statementBlock = new BoundBlock(bodyStatements, null, body.completesNormally(), body.span());
        return new Result(statementBlock, BuiltinType.UNIT);
    }

    /// Reports `value`, the snippet's value, when the host cannot receive it: `null`, whose type is no type of the
    /// host (E0254), or a value of a compound type, which is several scalars (E0279).
    private void checkReturnable(BoundExpression value) {
        if (value.type() == NullType.NULL) {
            // As for a variable without a written type: no nullable type is meant more than another.
            context.report(DiagnosticCode.NULL_TYPE_NOT_INFERRED, value.span(), "state the snippet's result type");
        } else if (Layouts.isCompound(value.type())) {
            context.report(
                    DiagnosticCode.NOT_RETURNABLE_TO_HOST,
                    value.span(),
                    value.type().displayName());
        }
    }

    private record Result(BoundBlock body, Type type) {}
}
