package be.imgn.script.internal.semantics;

import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.syntax.SourceSpan;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// The rule for a value that is thrown away (milestone 4 design 3.3): an expression statement, the trailing
/// expression of a block used as a statement, and the body of an arm of a `match` or a branch of an `if` used as a
/// statement. Only a call (`new` and a collection's methods included), a block, an `if` or a `match` may stand
/// there; blocks, `if`s and `match`es are bound as statements, whose own parts follow the rule. Anything else is
/// unused (E0206), constructions included, and operations that call an operator definition (milestone 4 design 5),
/// which are written as operations. A call whose value is a `Result` must not be discarded (E0248): a mapped
/// exception, or a script function's error, is an expected failure that the script must handle. A call whose
/// value only contains a `Result`, such as a struct with a `Result` field, is not reported: what it holds is the
/// callee's data.
final class StatementRule {

    private StatementRule() {}

    /// Returns what discarding `value`, an expression bound in a discarded position, breaks: E0206 when it is not a
    /// call, E0248 when it is a call of a `Result`, and nothing (`null`) otherwise, when it has an error, or when
    /// it has the type `never`, whose value never exists to be thrown away.
    static @Nullable Violation check(BoundExpression value) {
        if (value.type().isError() || NeverOperands.isNever(value) || isCollectionMethodCall(value)) {
            return null;
        }
        if (!(value instanceof BoundExpression.Invocation call) || isOperatorCall(value) || isHandleProperty(value)) {
            return new Violation(DiagnosticCode.UNUSED_EXPRESSION, value.span(), List.of());
        }
        if (!(value.type() instanceof ResultType result)) {
            return null;
        }
        return new Violation(DiagnosticCode.RESULT_DISCARDED, value.span(), discardedResultArguments(call, result));
    }

    /// Returns whether `value` is a call of a method of a collection (`list.add(x)`, `c.get(i)`), which is a call;
    /// a property (`c.length`) is not.
    private static boolean isCollectionMethodCall(BoundExpression value) {
        return switch (value) {
            case BoundExpression.CollectionChange _ -> true;
            case BoundExpression.CollectionCall call -> !call.member().property();
            default -> false;
        };
    }

    /// Returns whether `value` reads `done` of a coroutine's handle (milestone 10 design 2.5), a property.
    private static boolean isHandleProperty(BoundExpression value) {
        return value instanceof BoundExpression.CoroutineCall call
                && call.member() == BoundExpression.CoroutineMember.DONE;
    }

    /// Returns whether `value` is an operation that calls an operator definition (milestone 4 design 5): it is
    /// written as an operation, and a discarded operation is unused, whatever it calls.
    private static boolean isOperatorCall(BoundExpression value) {
        return value instanceof BoundExpression.OperatorCall || value instanceof BoundExpression.UnaryOperatorCall;
    }

    /// Returns the arguments of E0248 for `call`, whose value is `result`: the callee's name, then the exception
    /// types a Java member maps (`BadInputException or QuietException`), or the error type in quotes.
    private static List<String> discardedResultArguments(BoundExpression.Invocation call, ResultType result) {
        if (MappedCalls.isMappedCall(call)) {
            var member = MappedCalls.memberOf(call);
            return List.of(MappedCalls.displayName(member), MappedCalls.exceptionNames(member));
        }
        var errorType = "'" + result.errorType().displayName() + "'";
        return List.of(calleeName(call), errorType);
    }

    private static String calleeName(BoundExpression.Invocation call) {
        return switch (call) {
            case BoundExpression.Call scriptCall -> scriptCall.function().name();
            case BoundExpression.ValueCall valueCall -> calleeName(valueCall.callee());
            case BoundExpression.BuiltinCall builtinCall ->
                builtinCall.function().name();
            case BoundExpression.HostFunctionCall hostCall -> hostCall.path();
            case BoundExpression.MemberCall memberCall -> memberCall.memberName();
            case BoundExpression.CoroutineInvocation coroutine -> calleeName(coroutine);
            case BoundExpression.JavaCall javaCall -> javaCall.method().name();
            case BoundExpression.JavaNew construction -> MappedCalls.displayName(construction.constructor());
            case BoundExpression.Print _ -> "print";
            case BoundExpression.OperatorCall operatorCall ->
                operatorCall.operator().qualifiedName();
            case BoundExpression.UnaryOperatorCall operatorCall ->
                operatorCall.operator().qualifiedName();
        };
    }

    /// Returns the name of the coroutine function `coroutine` starts, or `wait` for a join's result.
    private static String calleeName(BoundExpression.CoroutineInvocation coroutine) {
        return switch (coroutine) {
            case BoundExpression.Start start -> start.function().name();
            case BoundExpression.JoinResult _ -> "wait";
        };
    }

    /// Returns the name of the callee of a call through a function value: the variable, field or function it
    /// reads, or `function value` for any other expression.
    private static String calleeName(BoundExpression callee) {
        return switch (callee) {
            case BoundExpression.LocalRead read -> read.variable().name();
            case BoundExpression.ModuleVariableRead read -> read.variable().name();
            case BoundExpression.GlobalVariableRead read -> read.path();
            case BoundExpression.FieldRead read -> read.field().name();
            case BoundExpression.FunctionConstant constant
            when constant.function() instanceof FunctionSymbol function -> function.name();
            default -> "function value";
        };
    }

    /// A breach of the rule, to report as `code` at `span` with `arguments`, now or once the binder knows whether
    /// the end of a function's body is reachable.
    record Violation(DiagnosticCode code, SourceSpan span, List<String> arguments) {

        Violation {
            arguments = List.copyOf(arguments);
        }

        /// Reports this breach to `context`.
        void report(BindingContext context) {
            context.report(code, span, arguments.toArray());
        }
    }
}
