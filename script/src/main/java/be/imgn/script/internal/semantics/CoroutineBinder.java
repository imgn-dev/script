package be.imgn.script.internal.semantics;

import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.syntax.Block;
import be.imgn.script.internal.syntax.Expression;
import be.imgn.script.internal.syntax.SourceSpan;
import be.imgn.script.internal.syntax.Statement;
import java.util.List;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

/// Binds what coroutines add to the language (milestone 10 design 2): `start f(args)`, `wait next;`, `wait
/// seconds;`, `wait n ticks;`, `wait until condition;`, `wait handle;`, `wait f(args);` and the `wait f(args)` whose
/// result a `let`,
/// a `var` or an assignment to a `var` local takes, and the members of a `Coroutine` handle; and reports the misuse
/// of a coroutine function (E0311), a `wait` on a value it cannot wait on (E0312), a `wait` where it is not
/// allowed (E0313), and a wait for ticks on an engine whose clock counts seconds (E0315).
final class CoroutineBinder {

    private static final String WAIT_OUTSIDE_COROUTINE = "'wait' is only allowed in a coroutine fn";
    private static final String WAIT_IN_EXPRESSION = "'wait' cannot be part of an expression";
    private static final String WAIT_IN_LAMBDA = "'wait' is not allowed in a lambda";
    private static final String WAIT_IN_SNIPPET = "'wait' is not allowed in a snippet";
    private static final String WAIT_RESULT_PLACE = "the result of 'wait' can only be assigned to a local variable";
    private static final String WAIT_IN_FOR_VAR =
            "'wait' is not allowed in a 'for var' loop: its alias cannot outlive the suspension";

    private final BindingContext context;
    private final ExpressionBinder expressions;

    CoroutineBinder(BindingContext context, ExpressionBinder expressions) {
        this.context = context;
        this.expressions = expressions;
    }

    /// Reports `function`, a coroutine function, used at `span` other than in `start f(...)` (E0311).
    void reportMisuse(FunctionSymbol function, SourceSpan span) {
        context.report(
                DiagnosticCode.COROUTINE_MISUSED,
                span,
                function.name(),
                String.format(
                        Locale.ROOT,
                        "start it with 'start %1$s(...)' or wait for it with 'wait %1$s(...)'",
                        function.name()));
    }

    /// Binds `start f(args)` (design 2.2): `f` must be a coroutine function of the module or of an imported one,
    /// and each argument assignable to its parameter's type.
    BoundExpression bindStart(Expression.StartExpression start) {
        var call = ExpressionBinder.withoutParentheses(start.call()) instanceof Expression.CallExpression written
                ? written
                : null;
        var function = call == null ? null : coroutineCalledBy(call);
        if (call == null || function == null) {
            reportStartOperand(start.call());
            return new BoundExpression.ErrorExpression(start.span());
        }
        return bindStartOf(call, function, false, start.span());
    }

    /// Binds the start of `function` that `call` calls, `owned` for the child of a `wait f(args)` (design 4.6):
    /// each argument must be assignable to its parameter's type. Returns an erroneous expression after a report.
    private BoundExpression bindStartOf(
            Expression.CallExpression call, FunctionSymbol function, boolean owned, SourceSpan span) {
        var parameterTypes = function.signatureKnown() ? function.parameterTypes() : List.<Type>of();
        var arguments = expressions.bindArgumentValues(call.arguments(), parameterTypes);
        if (!function.signatureKnown()) {
            return new BoundExpression.ErrorExpression(span);
        }
        var checked = expressions.checkArguments(function.name(), parameterTypes, arguments, call.span());
        return checked == null
                ? new BoundExpression.ErrorExpression(span)
                : new BoundExpression.Start(function, checked, owned, span);
    }

    /// Binds `operand`, what follows a `start` that is no call of a coroutine function, a value or not, and reports
    /// it unless it is erroneous (E0312).
    private void reportStartOperand(Expression operand) {
        if (!expressions.bind(operand).type().isError()) {
            context.report(
                    DiagnosticCode.WRONG_COROUTINE_OPERAND, operand.span(), "'start' takes a call of a coroutine fn");
        }
    }

    /// Returns the coroutine function `call` calls by name, of the module or through an imported module, or
    /// `null` if its callee names none.
    private @Nullable FunctionSymbol coroutineCalledBy(Expression.CallExpression call) {
        var callee = ExpressionBinder.withoutParentheses(call.callee());
        Symbol symbol = null;
        if (callee instanceof Expression.NameExpression name) {
            symbol = context.scope().lookup(name.name());
            if (symbol instanceof FunctionSymbol) {
                context.recordName(name.name(), name.span());
            }
        } else if (callee instanceof Expression.MemberAccess) {
            symbol = context.exportNamedBy(callee);
        }
        return symbol instanceof FunctionSymbol function && function.coroutine() ? function : null;
    }

    /// Binds `wait next;`, `wait seconds;`, `wait n ticks;`, `wait handle;` or `wait f(args);` (design 2.3)
    /// where it stands, `inForVar` when in the body of a `for var` loop, into `statements`: the
    /// [BoundStatement.Wait], then, for `wait f(args);`, the discarded result of the child, which releases it.
    void bindWait(Statement.WaitStatement wait, boolean inForVar, List<BoundStatement> statements) {
        var syntax = wait.operand();
        var span = wait.span();
        if (syntax != null && wait.ticks()) {
            statements.add(bindTicks(syntax, span, inForVar));
            return;
        }
        var call = syntax == null ? null : coroutineCallIn(syntax);
        if (call != null) {
            bindJoinStatement(call, span, inForVar, statements);
            return;
        }
        var operand = syntax == null ? null : bindOperand(syntax);
        var allowed = !reportedPlace(span, inForVar);
        if (!allowed || (operand != null && operand.type().isError())) {
            statements.add(erroneous(span));
        } else if (operand == null) {
            statements.add(new BoundStatement.Wait(BoundStatement.WaitForm.NEXT, null, false, span));
        } else {
            var form = operand.type() == CoroutineType.COROUTINE
                    ? BoundStatement.WaitForm.HANDLE
                    : BoundStatement.WaitForm.SECONDS;
            statements.add(new BoundStatement.Wait(form, operand, false, span));
        }
    }

    /// Binds `wait f(args);` at `span`, `call` calling the coroutine function, `inForVar` when in the body of a
    /// `for var` loop, into `statements`: its suspension, then the discarded result of the child, which releases
    /// it.
    private void bindJoinStatement(
            CoroutineCall call, SourceSpan span, boolean inForVar, List<BoundStatement> statements) {
        var join = bindJoin(call.call(), call.function(), span, inForVar);
        if (join == null) {
            statements.add(erroneous(span));
        } else {
            statements.add(join.suspension());
            statements.add(new BoundStatement.Discard(join.result(), span));
        }
    }

    /// Binds `wait count ticks;` at `span`, `inForVar` when in the body of a `for var` loop: the count must be an
    /// `i32` or an `i64` (E0312), and the engine's clock count ticks (E0315).
    private BoundStatement bindTicks(Expression syntax, SourceSpan span, boolean inForVar) {
        var count = expressions.bindValue(syntax);
        var type = count.type();
        var valid = type.isError() || type == BuiltinType.I32 || type == BuiltinType.I64;
        if (!valid) {
            context.report(
                    DiagnosticCode.WRONG_COROUTINE_OPERAND,
                    syntax.span(),
                    "cannot wait for a count of ticks of type '" + type.displayName()
                            + "'; it must be an i32 or an i64");
        }
        var allowed = !reportedPlace(span, inForVar);
        var ticking = context.clockInTicks();
        if (allowed && !ticking) {
            context.report(DiagnosticCode.TICKS_UNAVAILABLE, span);
        }
        if (!valid || !allowed || !ticking || type.isError()) {
            return erroneous(span);
        }
        return new BoundStatement.Wait(BoundStatement.WaitForm.TICKS, count, false, span);
    }

    /// Binds `wait`, the value of a `let`, a `var` or an assignment where it stands (design 2.3), `inForVar` when
    /// in the body of a `for var` loop: its operand must be a call of a coroutine function, whose result it takes.
    /// Returns `null` after a report.
    @Nullable
    Join bindResultWait(Expression.WaitExpression wait, boolean inForVar) {
        var syntax = wait.operand();
        var call = syntax == null ? null : coroutineCallIn(syntax);
        if (call == null) {
            bindMisplaced(wait, WAIT_IN_EXPRESSION);
            return null;
        }
        return bindJoin(call.call(), call.function(), wait.span(), inForVar);
    }

    /// Binds `wait`, the value of an assignment to a place other than a `var` local, or of a compound assignment,
    /// which is not allowed (E0313): the place's indices would be evaluated before the suspension.
    void reportResultPlace(Expression.WaitExpression wait) {
        bindMisplaced(wait, WAIT_RESULT_PLACE);
    }

    /// Binds the `wait` of `wait f(args)` at `span`, `call` calling `function`: the owned child's start, then its
    /// join, and the result the join delivers. Returns `null` after a report.
    private @Nullable Join bindJoin(
            Expression.CallExpression call, FunctionSymbol function, SourceSpan span, boolean inForVar) {
        var start = bindStartOf(call, function, true, call.span());
        if (reportedPlace(span, inForVar) || start.type().isError()) {
            return null;
        }
        var wait = new BoundStatement.Wait(BoundStatement.WaitForm.CALL, start, false, span);
        return new Join(wait, new BoundExpression.JoinResult(function.returnType(), span));
    }

    /// Returns the call of a coroutine function that `operand`, the operand of a `wait`, is, or `null` if it is
    /// none.
    private @Nullable CoroutineCall coroutineCallIn(Expression operand) {
        if (ExpressionBinder.withoutParentheses(operand) instanceof Expression.CallExpression call) {
            var function = coroutineCalledBy(call);
            return function == null ? null : new CoroutineCall(call, function);
        }
        return null;
    }

    /// Returns the `wait` that `value`, the value of a declaration or an assignment, is, or `null` if it is none.
    static Expression.@Nullable WaitExpression waitIn(Expression value) {
        return ExpressionBinder.withoutParentheses(value) instanceof Expression.WaitExpression wait ? wait : null;
    }

    /// Binds `wait until condition;` (design 2.3) where it stands, `inForVar` when in the body of a `for var` loop,
    /// as the loop `while !condition { wait next; }`: tested at once, then at each tick.
    BoundStatement bindWaitUntil(Statement.WaitUntilStatement wait, boolean inForVar) {
        var condition = context.requireType(expressions.bindValue(wait.condition()), BuiltinType.BOOL);
        var span = wait.span();
        if (reportedPlace(span, inForVar) || condition.type().isError()) {
            return erroneous(span);
        }
        var negated = new BoundExpression.Unary(
                BoundUnaryOperator.BOOL_NOT, condition, BuiltinType.BOOL, condition.span(), condition.span());
        var constantTrue = context.folder().fold(negated) instanceof ConstantFolder.Value(Boolean value) && value;
        var next = new BoundStatement.Wait(BoundStatement.WaitForm.NEXT, null, true, span);
        var body = new BoundBlock(List.of(next), null, true, span);
        var completes = !constantTrue && ExpressionCompletion.completesNormally(condition);
        return new BoundStatement.While(new LoopTarget(), negated, body, constantTrue, completes, span);
    }

    /// Returns whether `body`, the body of a loop being bound, holds a `wait` statement at any depth, in the
    /// body of a coroutine function: the loop can suspend (design 4.4). A `wait` inside an expression, which is an
    /// error, counts too; one inside a lambda does not.
    boolean suspends(Block body) {
        var target = context.returnTarget();
        return target != null && target.coroutine() && !context.inLambda() && WaitFinder.holdsWait(body);
    }

    /// Binds a `wait` written inside an expression, which is not allowed there (E0313).
    BoundExpression bindWaitExpression(Expression.WaitExpression wait) {
        bindMisplaced(wait, WAIT_IN_EXPRESSION);
        return new BoundExpression.ErrorExpression(wait.span());
    }

    /// Binds the operand of `wait`, which stands where it is not allowed, and reports it with `message` (E0313).
    private void bindMisplaced(Expression.WaitExpression wait, String message) {
        var operand = wait.operand();
        if (operand != null) {
            var call = coroutineCallIn(operand);
            if (call != null) {
                bindStartOf(call.call(), call.function(), true, operand.span());
            } else {
                expressions.bindValue(operand);
            }
        }
        context.report(DiagnosticCode.WAIT_MISPLACED, wait.span(), message);
    }

    /// Returns whether a `wait` statement at `span` stands where it is not allowed (design 2.4), after reporting
    /// it (E0313); `inForVar` when in the body of a `for var` loop.
    private boolean reportedPlace(SourceSpan span, boolean inForVar) {
        var target = context.returnTarget();
        String misplaced = null;
        if (context.inLambda()) {
            misplaced = WAIT_IN_LAMBDA;
        } else if (context.inSnippet()) {
            misplaced = WAIT_IN_SNIPPET;
        } else if (target == null || !target.coroutine()) {
            misplaced = WAIT_OUTSIDE_COROUTINE;
        } else if (context.inValue()) {
            misplaced = WAIT_IN_EXPRESSION;
        } else if (inForVar) {
            misplaced = WAIT_IN_FOR_VAR;
        }
        if (misplaced != null) {
            context.report(DiagnosticCode.WAIT_MISPLACED, span, misplaced);
        }
        return misplaced != null;
    }

    /// Binds the operand of `wait` that is no call of a coroutine function: seconds, an `f32`, or a `Coroutine`;
    /// any other value is E0312. Returns an erroneous expression after a report.
    private BoundExpression bindOperand(Expression operand) {
        var bound = expressions.bindValue(operand);
        var type = bound.type();
        if (type.isError() || type == BuiltinType.F32 || type == CoroutineType.COROUTINE) {
            return bound;
        }
        context.report(DiagnosticCode.WRONG_COROUTINE_OPERAND, operand.span(), wrongOperand(operand, type));
        return new BoundExpression.ErrorExpression(operand.span());
    }

    /// Returns the message of E0312 for a `wait` on `operand`, of type `type`: with the hint to write an integer
    /// literal as a float.
    private String wrongOperand(Expression operand, Type type) {
        var message = "cannot wait on a value of type '" + type.displayName()
                + "'; wait takes seconds (f32), a Coroutine, or a coroutine call";
        if (ExpressionBinder.withoutParentheses(operand) instanceof Expression.IntegerLiteral literal) {
            var hint = context.clockInTicks()
                    ? "; write " + literal.value() + ".0 for seconds or " + literal.value() + " ticks"
                    : "; write " + literal.value() + ".0";
            return message + hint;
        }
        return message;
    }

    /// Returns the statement that stands for an erroneous one at `span`, after its report.
    static BoundStatement erroneous(SourceSpan span) {
        return new BoundStatement.ExpressionStatement(new BoundExpression.ErrorExpression(span), span);
    }

    /// The `wait` of `wait f(args)`, its suspension, and the result of the child it joins, which the statement
    /// after it takes.
    record Join(BoundStatement.Wait suspension, BoundExpression.JoinResult result) {}

    /// A call of the coroutine function `function`.
    private record CoroutineCall(Expression.CallExpression call, FunctionSymbol function) {}
}
