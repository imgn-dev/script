package be.imgn.script.internal.semantics;

import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.semantics.LocalVariable.LocalKind;
import be.imgn.script.internal.syntax.Expression;
import be.imgn.script.internal.syntax.SourceSpan;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// Binds lambdas (milestone 6 design 1.2, 1.3): their types, from what is written and from the expected function
/// type, their bodies, each a function body of its own, and their captures.
final class LambdaBinder {

    /// The length of the keyword `fn`, where diagnostics about a lambda as a whole point.
    private static final int KEYWORD_LENGTH = 2;

    private final BindingContext context;
    private final ExpressionBinder expressions;

    LambdaBinder(BindingContext context, ExpressionBinder expressions) {
        this.context = context;
        this.expressions = expressions;
    }

    /// Binds `syntax` as the key function of `sortBy` (milestone 6 design 4.1): its parameter types are written or
    /// taken from `expected`, whose result is ignored, and its result type is written or given by its body, which
    /// the caller then checks.
    BoundExpression bindKey(Expression.Lambda syntax, FunctionType expected) {
        return bind(syntax, expected, true);
    }

    /// Binds `syntax` where a value of type `expected` is expected, if not `null`: the parameter types are written
    /// or taken from an expected function type (E0290 when neither gives one, E0291 when the counts differ), and
    /// so is the result, which an expression body may give instead (rule 2). A lambda that captures nothing is
    /// its installation's constant ([BoundExpression.FunctionConstant]); one that captures is a
    /// [BoundExpression.Lambda]. A lambda whose type is not known is erroneous, its body still checked.
    BoundExpression bind(Expression.Lambda syntax, @Nullable Type expected) {
        return bind(syntax, expected, false);
    }

    /// Binds `syntax` as [#bind(Expression.Lambda, Type)] does; when `resultFromBody`, the result type is not
    /// taken from `expected`.
    private BoundExpression bind(Expression.Lambda syntax, @Nullable Type expected, boolean resultFromBody) {
        var keyword = new SourceSpan(syntax.span().start(), syntax.span().start() + KEYWORD_LENGTH);
        var countDiffers = reportsCountMismatch(syntax, expected, keyword);
        var expectedType = !countDiffers && expected instanceof FunctionType function ? function : null;
        if (countDiffers) {
            expected = BuiltinType.ERROR;
        }
        var parameterTypes = parameterTypesOf(syntax, expectedType, expected, keyword);
        var result = resultTypeOf(syntax, resultFromBody ? null : expectedType);
        var signature = new FunctionSymbol(
                LambdaSymbol.NAME,
                parameterTypes,
                result == null ? BuiltinType.UNIT : result,
                false,
                true,
                keyword,
                new FunctionSymbol.DeclaredIn(context.moduleName(), null));
        var lambda = bindBody(syntax, signature, result);
        var captures = lambda.captures();
        if (countDiffers
                || lambda.type().parameterTypes().stream().anyMatch(Type::isError)
                || lambda.type().resultType().isError()
                || !context.types().fitsLimits(lambda.type(), keyword)) {
            return new BoundExpression.ErrorExpression(syntax.span());
        }
        if (captures.isEmpty()) {
            return new BoundExpression.FunctionConstant(lambda, lambda.type(), syntax.span());
        }
        var sources = new ArrayList<BoundExpression>();
        for (var capture : captures) {
            sources.add(new BoundExpression.LocalRead(capture.source(), syntax.span()));
        }
        return new BoundExpression.Lambda(lambda, sources, syntax.span());
    }

    /// Returns the result type of `syntax`: written, or taken from `expectedType`; `null` when neither gives one,
    /// and the body will.
    private @Nullable Type resultTypeOf(Expression.Lambda syntax, @Nullable FunctionType expectedType) {
        var resultSyntax = syntax.resultType();
        if (resultSyntax != null) {
            return context.resolveType(resultSyntax);
        }
        return expectedType == null ? null : expectedType.resultType();
    }

    /// Reports `syntax` if `expected` is a function type with another number of parameters (E0291), and returns
    /// whether it is.
    private boolean reportsCountMismatch(Expression.Lambda syntax, @Nullable Type expected, SourceSpan keyword) {
        if (!(expected instanceof FunctionType expectedType)
                || expectedType.parameterTypes().size() == syntax.parameters().size()) {
            return false;
        }
        context.report(
                DiagnosticCode.LAMBDA_PARAMETER_COUNT,
                keyword,
                parameterCount(syntax.parameters().size()),
                expectedType.displayName(),
                expectedType.parameterTypes().size());
        return true;
    }

    /// Returns the types of the parameters of `syntax`: written, or taken from `expectedType`. A parameter
    /// without either is reported once for the lambda (E0290), unless `expected` is erroneous, and has the error
    /// type.
    private List<Type> parameterTypesOf(
            Expression.Lambda syntax,
            @Nullable FunctionType expectedType,
            @Nullable Type expected,
            SourceSpan keyword) {
        var types = new ArrayList<Type>();
        var reported = expected != null && expected.isError();
        for (var index = 0; index < syntax.parameters().size(); index++) {
            var written = syntax.parameters().get(index).type();
            if (written != null) {
                types.add(context.resolveType(written));
            } else if (expectedType != null) {
                types.add(expectedType.parameterTypes().get(index));
            } else {
                if (!reported) {
                    context.report(DiagnosticCode.LAMBDA_PARAMETERS_NOT_INFERRED, keyword);
                    reported = true;
                }
                types.add(BuiltinType.ERROR);
            }
        }
        return types;
    }

    /// Binds the body of `syntax`, whose `return` statements return from `signature`, as a function body of its
    /// own (rule 3) in a scope that declares its parameters and captures what is found beyond it, and returns
    /// the completed lambda; `result` is its result type, or `null` for one an expression body gives.
    private LambdaSymbol bindBody(Expression.Lambda syntax, FunctionSymbol signature, @Nullable Type result) {
        var parameters = new ArrayList<LocalVariable>();
        for (var index = 0; index < syntax.parameters().size(); index++) {
            var parameter = syntax.parameters().get(index);
            parameters.add(new LocalVariable(
                    parameter.name(),
                    signature.parameterTypes().get(index),
                    LocalKind.PARAMETER,
                    parameter.nameSpan()));
        }
        var lambda = new LambdaSymbol(parameters, context.enclosingFunction(), syntax, signature, context.inSnippet());
        var captures = new LambdaCaptures(lambda);
        var enclosing = context.enterLambda(captures);
        var completed = false;
        try {
            for (var parameter : parameters) {
                if (context.checkDeclarable(parameter.name(), parameter.declarationSpan())) {
                    context.declare(parameter, parameter.declarationSpan());
                }
            }
            var body = syntax.blockBody()
                    ? new Body(bindBlockBody(syntax, signature), signature.returnType())
                    : bindExpressionBody(syntax.body(), signature, result);
            lambda.complete(
                    new FunctionType(signature.parameterTypes(), body.resultType()), captures.captures(), body.block());
            completed = true;
        } finally {
            context.exitLambda(enclosing, completed ? lambda : null);
        }
        return lambda;
    }

    /// Binds a block body: a function body, which returns a value of the lambda's result type on every path, if
    /// it has one (E0222, naming the lambda `lambda`).
    private BoundBlock bindBlockBody(Expression.Lambda syntax, FunctionSymbol signature) {
        var block = ((Expression.BlockExpression) syntax.body()).block();
        var body = expressions.statements().bindFunctionBody(block, FunctionBinder.returnsValue(signature));
        FunctionBinder.checkEnd(context, body, signature, signature.nameSpan());
        return body.block();
    }

    /// Binds an expression body as the body of a function that returns its value: one of type `result` when that
    /// is known and not unit, an expression statement when it is unit, or, when it is `null`, the expression's own
    /// value, which gives the result type, and none when the expression has no value or never completes.
    private Body bindExpressionBody(Expression body, FunctionSymbol signature, @Nullable Type result) {
        var span = body.span();
        if (result != null && result != BuiltinType.UNIT) {
            var value = expressions.bindAs(body, result);
            return new Body(returning(value, span), result);
        }
        if (result != null) {
            return new Body(statementBody(expressions.statements().bindLambdaStatement(body), span), result);
        }
        var value = expressions.bind(body);
        var type = value.type();
        if (type == BuiltinType.UNIT || type == NeverType.NEVER) {
            return new Body(statementBody(new BoundStatement.ExpressionStatement(value, span), span), BuiltinType.UNIT);
        }
        checkReturnsWithoutValue(value, signature, type);
        return new Body(returning(value, span), type);
    }

    /// Reports each `return` without a value in the expression body `value`, which gives the lambda the result
    /// type `type` (E0220): the body was bound before its result was known, as if it had none.
    private void checkReturnsWithoutValue(BoundExpression value, FunctionSymbol signature, Type type) {
        if (type.isError()) {
            return;
        }
        var walker = new BoundTreeWalker(
                statement -> {
                    if (statement instanceof BoundStatement.Return returnStatement && returnStatement.value() == null) {
                        context.report(
                                DiagnosticCode.RETURN_WITHOUT_VALUE,
                                returnStatement.span(),
                                signature.name(),
                                type.displayName());
                    }
                },
                _ -> {});
        walker.walk(value);
    }

    private static BoundBlock returning(BoundExpression value, SourceSpan span) {
        return new BoundBlock(List.of(new BoundStatement.Return(value, span)), null, false, span);
    }

    private static BoundBlock statementBody(BoundStatement statement, SourceSpan span) {
        return new BoundBlock(List.of(statement), null, statement.completesNormally(), span);
    }

    /// Returns how E0291 counts `count` parameters: `1 parameter`, `2 parameters`.
    private static String parameterCount(int count) {
        return count + (count == 1 ? " parameter" : " parameters");
    }

    /// A bound body and the lambda's result type.
    private record Body(BoundBlock block, Type resultType) {}
}
