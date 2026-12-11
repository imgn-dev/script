package be.imgn.script.internal.semantics;

import be.imgn.script.internal.semantics.LocalVariable.LocalKind;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;

/// Decides how each lambda is compiled (milestone 6 design 2.2, F11 rule 1), once its module or snippet is
/// bound:
///
/// - **inlined** when it is written directly as the function argument of a collection member (design 4.2),
///   in a module or a snippet;
/// - **direct** when it is called where it is written, `(fn(x: i32) => x + k)(3)`, or bound to a `let` local
///   whose every mention in the same body is the callee of a call: a mention inside another lambda's body is a
///   capture, which is not one; unless its captures and parameters need more than 255 parameter slots;
/// - **scoped** when it captures and is written directly as an argument of a script call (a function, method or
///   operator of the module, or a call through a function value), outside a snippet;
/// - **allocating** otherwise.
///
/// A lambda that captures nothing is an installation constant unless it is inlined or direct. The form never
/// changes an identity (design 1.6).
public final class LambdaForms {

    /// The most parameter slots a JVM method has.
    private static final int MAXIMUM_PARAMETER_SLOTS = 255;

    private LambdaForms() {}

    /// Decides the form of every lambda written directly in `bodies`, the code of each body of a module or a
    /// snippet: its top-level statements, each function's body and each lambda's.
    static void decide(List<List<BoundStatement>> bodies, BindingContext context) {
        for (var body : bodies) {
            var finder = new FormFinder(context);
            var walker = new BoundTreeWalker(finder::visit, finder::visit);
            for (var statement : body) {
                walker.walk(statement);
            }
            finder.decideLocals();
        }
    }

    /// Returns the operands of `invocation`, in evaluation order ([Operands#of(BoundExpression.Invocation)]), each
    /// scoped lambda among them replaced by the reads of its captures, which are operands of the call at its
    /// position (design F11 rule 3), except the captures of `for var` aliases, which the call copies.
    public static List<BoundExpression> withScopedCaptures(BoundExpression.Invocation invocation) {
        return withCaptures(
                Operands.of(invocation),
                operand -> operand instanceof BoundExpression.Lambda lambda
                        && lambda.lambda().form() == LambdaForm.SCOPED);
    }

    /// Returns `operands`, the operands of an operation, each scoped or inlined lambda among them replaced by the
    /// reads of its captures, as [#withScopedCaptures(BoundExpression.Invocation)] does: an inlined lambda's
    /// captures are operands of the member it is passed to, at its position (design 4.2).
    public static List<BoundExpression> withScopedCaptures(List<BoundExpression> operands) {
        return withCaptures(
                operands,
                operand -> operand instanceof BoundExpression.Lambda lambda
                        && (lambda.lambda().form() == LambdaForm.SCOPED
                                || lambda.lambda().form() == LambdaForm.INLINED));
    }

    /// Returns the operands of `collection` ([Operands#of(BoundExpression.CollectionExpression)]), for the checks
    /// made while binding, before the forms are decided: a lambda written as the argument of a member that takes
    /// a function will be inlined, and stands for its captures, as [#withScopedCaptures(List)] says.
    static List<BoundExpression> withFutureInlinedCaptures(BoundExpression.CollectionExpression collection) {
        var operands = Operands.of(collection);
        var member = switch (collection) {
            case BoundExpression.CollectionCall call -> call.member();
            case BoundExpression.CollectionChange change -> change.member();
            default -> null;
        };
        if (member == null || !member.takesFunction()) {
            return operands;
        }
        return withCaptures(operands, operand -> operand instanceof BoundExpression.Lambda);
    }

    /// Returns the operands of `invocation` as [#withScopedCaptures(BoundExpression.Invocation)] does, for the
    /// checks made while binding, before the forms are decided: a lambda that captures, written directly as an
    /// argument of a script call outside a snippet, will be scoped.
    static List<BoundExpression> withFutureScopedCaptures(BoundExpression.Invocation invocation, boolean inSnippet) {
        var operands = Operands.of(invocation);
        if (inSnippet || !isScriptCall(invocation)) {
            return operands;
        }
        var first = invocation instanceof BoundExpression.ValueCall ? 1 : 0;
        var expanded = new ArrayList<>(operands.subList(0, first));
        expanded.addAll(withCaptures(
                operands.subList(first, operands.size()), operand -> operand instanceof BoundExpression.Lambda));
        return expanded;
    }

    /// Returns whether `invocation` calls script code it takes a scoped value to: a function, method or operator
    /// of the module, or a function value.
    static boolean isScriptCall(BoundExpression.Invocation invocation) {
        return invocation instanceof BoundExpression.Call
                || invocation instanceof BoundExpression.ValueCall
                || invocation instanceof BoundExpression.OperatorCall
                || invocation instanceof BoundExpression.UnaryOperatorCall;
    }

    /// Returns the arguments of `invocation`, a script call: its operands, without the callee of a call through
    /// a function value.
    private static List<BoundExpression> argumentsOf(BoundExpression.Invocation invocation) {
        return invocation instanceof BoundExpression.ValueCall call ? call.arguments() : Operands.of(invocation);
    }

    private static List<BoundExpression> withCaptures(
            List<BoundExpression> operands, Predicate<BoundExpression> scoped) {
        var expanded = new ArrayList<BoundExpression>();
        for (var operand : operands) {
            if (!scoped.test(operand)) {
                expanded.add(operand);
                continue;
            }
            for (var capture : ((BoundExpression.Lambda) operand).captures()) {
                if (!(capture instanceof BoundExpression.LocalRead read
                        && read.variable().kind() == LocalKind.ALIAS)) {
                    expanded.add(capture);
                }
            }
        }
        return expanded;
    }

    /// Returns the lambda `expression` writes, if it is a lambda literal standing there: a lambda that captures,
    /// or the constant of one that does not, at the lambda's own position (a constant's use names it elsewhere).
    public static @Nullable LambdaSymbol literalOf(BoundExpression expression) {
        return switch (expression) {
            case BoundExpression.Lambda lambda -> lambda.lambda();
            case BoundExpression.FunctionConstant(LambdaSymbol lambda, var _, var span)
            when span.equals(lambda.span()) -> lambda;
            default -> null;
        };
    }

    /// Walks one body and decides the forms of the lambdas written directly in it.
    private static final class FormFinder {

        private final BindingContext context;

        /// The `let` locals bound to a lambda literal, in the order of their declarations.
        private final Map<LocalVariable, LambdaSymbol> boundLambdas = new LinkedHashMap<>();

        /// For each local of a function type, how many times the body mentions it. Only looked up, never iterated.
        private final IdentityHashMap<LocalVariable, Integer> mentions = new IdentityHashMap<>();

        /// For each local of a function type, how many of its mentions are callees. Only looked up, never
        /// iterated.
        private final IdentityHashMap<LocalVariable, Integer> calleeMentions = new IdentityHashMap<>();

        FormFinder(BindingContext context) {
            this.context = context;
        }

        private void visit(BoundStatement statement) {
            if (statement instanceof BoundStatement.VariableDeclaration declaration
                    && declaration.variable().kind() == LocalKind.LET) {
                var lambda = literalOf(declaration.initializer());
                if (lambda != null) {
                    boundLambdas.put(declaration.variable(), lambda);
                }
            }
        }

        private void visit(BoundExpression expression) {
            switch (expression) {
                case BoundExpression.LocalRead read
                when read.type() instanceof FunctionType -> mentions.merge(read.variable(), 1, Integer::sum);
                case BoundExpression.ValueCall call -> visitValueCall(call);
                case BoundExpression.CollectionCall call when call.member().takesFunction() -> inline(call.arguments());
                case BoundExpression.CollectionChange change
                when change.member().takesFunction() -> inline(change.arguments());
                case BoundExpression.Invocation invocation when isScriptCall(invocation) -> scopeArguments(invocation);
                default -> {
                    // Decides no form.
                }
            }
        }

        /// Makes inlined each lambda literal among `arguments`, those of a collection member that takes a function.
        private static void inline(List<BoundExpression> arguments) {
            for (var argument : arguments) {
                var lambda = literalOf(argument);
                if (lambda != null) {
                    lambda.decideForm(LambdaForm.INLINED);
                }
            }
        }

        private void visitValueCall(BoundExpression.ValueCall call) {
            if (call.callee() instanceof BoundExpression.LocalRead read) {
                calleeMentions.merge(read.variable(), 1, Integer::sum);
            }
            var called = literalOf(call.callee());
            if (called != null && fitsDirect(called)) {
                called.decideForm(LambdaForm.DIRECT);
            }
            scopeArguments(call);
        }

        /// Makes each lambda that captures written directly as an argument of `invocation`, a script call,
        /// scoped, outside a snippet.
        private void scopeArguments(BoundExpression.Invocation invocation) {
            if (context.inSnippet()) {
                return;
            }
            for (var argument : argumentsOf(invocation)) {
                if (argument instanceof BoundExpression.Lambda lambda) {
                    lambda.lambda().decideForm(LambdaForm.SCOPED);
                }
            }
        }

        /// Makes direct each lambda bound to a `let` local that the body mentions only as a callee.
        private void decideLocals() {
            for (var entry : boundLambdas.entrySet()) {
                var local = entry.getKey();
                var lambda = entry.getValue();
                var mentioned = mentions.getOrDefault(local, 0);
                if (mentioned.equals(calleeMentions.getOrDefault(local, 0)) && fitsDirect(lambda)) {
                    lambda.decideForm(LambdaForm.DIRECT);
                }
            }
        }

        /// Returns whether the method of `lambda` as a direct lambda, taking its captures then its parameters,
        /// fits in the JVM's parameter slots.
        private boolean fitsDirect(LambdaSymbol lambda) {
            var slots = 0;
            for (var capture : lambda.captures()) {
                slots += context.layouts().layoutOf(capture.variable().type()).scalarCount();
            }
            for (var parameter : lambda.parameters()) {
                slots += context.layouts().layoutOf(parameter.type()).scalarCount();
            }
            return slots <= MAXIMUM_PARAMETER_SLOTS;
        }
    }
}
