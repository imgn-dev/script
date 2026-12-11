package be.imgn.script.internal.semantics;

import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.java.StructRecord;
import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.syntax.Expression;
import be.imgn.script.internal.syntax.SnippetSyntax;
import be.imgn.script.internal.syntax.SourceSpan;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import org.jspecify.annotations.Nullable;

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
        context.enterSnippet();
        this.statements = new ExpressionBinder(context).statements();
    }

    BoundSnippet bind(SnippetSyntax snippet, ExpectedResult expected) {
        var result = switch (expected) {
            case ExpectedResult.Exactly(var type)
            when type == BuiltinType.UNIT ->
                new Result(statements.bindStatementBlock(snippet.body()), BuiltinType.UNIT, null);
            case ExpectedResult.Exactly(var type) -> new Result(bindTyped(snippet, type), type, null);
            case ExpectedResult.AsRecord(var struct, var record) ->
                new Result(bindTyped(snippet, struct), struct, record);
            case ExpectedResult.Any _ -> bindUntyped(snippet);
        };
        var lambdas = context.lambdas();
        checkLambdas(result.body(), lambdas);
        var roots = new ArrayList<BoundStatement>();
        roots.add(new BoundStatement.BlockStatement(result.body()));
        for (var lambda : lambdas) {
            roots.add(new BoundStatement.BlockStatement(lambda.body()));
        }
        UnreadResultWarning.check(roots, context);
        var patterns = context.analysePatterns(roots);
        return new BoundSnippet(
                snippet.source(),
                result.body(),
                result.type(),
                result.record(),
                List.of(),
                lambdas,
                context.dependencies(),
                patterns);
    }

    /// Numbers `lambdas`, the snippet's, decides their forms, and reports each that is neither direct nor inlined
    /// (E0294): a function value would keep the snippet's class alive, which the snippet cache evicts (milestone 6
    /// design 6.8).
    private void checkLambdas(BoundBlock body, List<LambdaSymbol> lambdas) {
        Checker.numberLambdas(lambdas);
        var bodies = new ArrayList<List<BoundStatement>>();
        bodies.add(List.of(new BoundStatement.BlockStatement(body)));
        for (var lambda : lambdas) {
            bodies.add(lambda.body().statements());
        }
        LambdaForms.decide(bodies, context);
        for (var lambda : lambdas) {
            if (lambda.form() != LambdaForm.DIRECT && lambda.form() != LambdaForm.INLINED) {
                context.report(
                        DiagnosticCode.LAMBDA_IN_SNIPPET, lambda.signature().nameSpan());
            }
        }
    }

    /// Binds a snippet that must end with a trailing expression of a type assignable to `type` (milestone 3 design
    /// 3.2), as a block used as a value; a struct type checks the value against the struct (milestone 4
    /// design 8.3).
    private BoundBlock bindTyped(SnippetSyntax snippet, Type type) {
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
        return body;
    }

    /// Binds a snippet with no stated type: a trailing expression with a value gives the result, whatever its type,
    /// except a compound value the host cannot receive (E0279, milestone 4 design 8.3): a struct with a primary
    /// record is returned as that record. An `if` without `else` has no value, so it is bound as a statement, as in
    /// a block used as a statement.
    private Result bindUntyped(SnippetSyntax snippet) {
        var trailing = snippet.body().trailingExpression();
        var hasNoValue = trailing == null
                || (ExpressionBinder.withoutParentheses(trailing) instanceof Expression.IfExpression ifExpression
                        && ifExpression.elseBlock() == null);
        if (hasNoValue) {
            return new Result(statements.bindStatementBlock(snippet.body()), BuiltinType.UNIT, null);
        }
        var body = statements.bindValueBlock(snippet.body());
        var value = body.value();
        var record = value == null ? null : returnedRecordOf(value);
        if (value == null || (value.type() != BuiltinType.UNIT && value.type() != NeverType.NEVER)) {
            return new Result(body, ExpressionBinder.valueType(body), record);
        }
        // A trailing call without a value, or a block or `if` without one, runs as the snippet's last statement; so
        // does a trailing value that never completes.
        var bodyStatements = new ArrayList<>(body.statements());
        bodyStatements.add(new BoundStatement.ExpressionStatement(value, value.span()));
        var statementBlock = new BoundBlock(bodyStatements, null, body.completesNormally(), body.span());
        return new Result(statementBlock, BuiltinType.UNIT, null);
    }

    /// Returns the record the host receives `value`, the snippet's value, as: the primary record of a struct with
    /// one (milestone 4 design 8.3), else `null`. Reports `value` when the host cannot receive it: `null`, whose
    /// type is no type of the host (E0254), or a value of any other compound type, which is several scalars
    /// (E0279).
    private @Nullable Class<? extends Record> returnedRecordOf(BoundExpression value) {
        Class<? extends Record> record = null;
        if (value.type() == NullType.NULL) {
            // As for a variable without a written type: no nullable type is meant more than another.
            context.report(DiagnosticCode.NULL_TYPE_NOT_INFERRED, value.span(), "state the snippet's result type");
        } else if (context.layouts().holdsCounted(value.type()) || value.type() == SubscriptionType.SUBSCRIPTION) {
            // No collection, function value or subscription crosses to the host (milestone 5 design 9, milestone 6
            // design 1.1, 9.3).
            context.report(
                    DiagnosticCode.NOT_RETURNABLE_TO_HOST,
                    value.span(),
                    value.type().displayName());
        } else if (Layouts.isCompound(value.type())) {
            record = primaryRecordOf(value.type());
            if (record == null) {
                context.report(
                        DiagnosticCode.NOT_RETURNABLE_TO_HOST,
                        value.span(),
                        value.type().displayName());
            }
        }
        return record;
    }

    /// Returns the primary record of `type` on the engine, or `null` if it is not a struct or has none.
    private @Nullable Class<? extends Record> primaryRecordOf(Type type) {
        if (type instanceof StructType(var symbol)) {
            var records = context.javaClasses().structRecords();
            return records.primaryRecord(symbol).map(StructRecord::record).orElse(null);
        }
        return null;
    }

    /// A bound snippet's body, its result type and the record class a struct result is returned as, if any.
    private record Result(
            BoundBlock body, Type type, @Nullable Class<? extends Record> record) {}
}
