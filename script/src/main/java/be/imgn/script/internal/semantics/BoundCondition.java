package be.imgn.script.internal.semantics;

import be.imgn.script.internal.syntax.SourceSpan;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// The condition of an arm of a bound `if`: a `bool` expression, or the test of an `if let` (milestone 3 design 4.6,
/// milestone 4 design 4.5).
///
/// Every condition starts by evaluating its [#head()], once; whether the arm is taken depends on that value only. So
/// the completion analysis and lowering treat a condition through its head, as they treat a `bool` condition.
public sealed interface BoundCondition {

    /// The expression the condition evaluates first: the `bool` condition, or the scrutinee of an `if let`.
    BoundExpression head();

    /// Returns this condition with `head` in place of its head, for lowering.
    BoundCondition withHead(BoundExpression head);

    /// Returns the variable a condition of milestone 3 binds for its arm's block, or `null` if it binds none; a
    /// [PatternMatch] lists its own.
    default @Nullable LocalVariable binding() {
        return null;
    }

    /// A `bool` expression: the arm is taken when it is `true`.
    record BooleanCondition(BoundExpression head) implements BoundCondition {

        @Override
        public BoundCondition withHead(BoundExpression head) {
            return new BooleanCondition(head);
        }
    }

    /// `if let pattern = head` over a nullable value, the pattern a name or `_`: the arm is taken when the value is
    /// not `null`. The value is stored in a hidden variable, so that it is evaluated once and never left on the
    /// operand stack across the test (plan amendment 17), and then in the binding, if any. Over a value that cannot
    /// be `null`, the pattern cannot fail: the pattern analysis reports it (E0247), and the binding has the value's
    /// type.
    ///
    /// @param head the scrutinee, of a nullable type `T?` unless the pattern analysis reports it
    /// @param scrutinee the hidden variable that holds the scrutinee's value, of type `T?`
    /// @param binding the immutable variable the pattern binds, of type `T`, in scope in the arm's block;
    ///     `null` for `_`
    record NonNullMatch(
            BoundExpression head,
            LocalVariable scrutinee,
            @Nullable LocalVariable binding) implements BoundCondition {

        @Override
        public BoundCondition withHead(BoundExpression head) {
            return new NonNullMatch(head, scrutinee, binding);
        }
    }

    /// `if let Ok(p) = head` or `if let Err(p) = head` over a call that maps exceptions to results (milestone 3
    /// design 6.3): the arm is taken when the call returns (`Ok`) or when it throws a mapped exception (`Err`). The
    /// head is a [BoundExpression.JavaCall] or [BoundExpression.JavaNew] of type [ResultType], which the spilling
    /// places on an empty operand stack, since the handler of a mapped exception resumes with an empty stack
    /// (milestone 4 design 7.5).
    ///
    /// @param head the mapped call
    /// @param variant which outcome takes the arm
    /// @param binding the immutable variable the inner pattern binds, of the call's value type for `Ok` and of its
    ///     error type for `Err`, in scope in the arm's block; `null` for `_`
    /// @param mapping the linkage constant of the call's exception mapping
    record ResultMatch(
            BoundExpression head,
            ResultVariant variant,
            @Nullable LocalVariable binding,
            MappingConstant mapping) implements BoundCondition {

        public ResultMatch {
            var isCall = head instanceof BoundExpression.JavaCall || head instanceof BoundExpression.JavaNew;
            if (!isCall || !(head.type() instanceof ResultType)) {
                throw new IllegalArgumentException("the head of a result match must be a mapped Java call: " + head);
            }
        }

        @Override
        public BoundCondition withHead(BoundExpression head) {
            return new ResultMatch(head, variant, binding, mapping);
        }
    }

    /// `if let pattern = head` with any pattern but milestone 3's forms, which [NonNullMatch] and [ResultMatch] bind
    /// (milestone 4 design 4.5): the arm is taken when the value of `head` matches `pattern`.
    ///
    /// @param head the scrutinee
    /// @param pattern the pattern, [BoundPattern.Invalid] after an error
    /// @param bindings the immutable variables the pattern binds, in written order, in scope in the arm's block
    /// @param span the span of the condition, from `let` to the end of the scrutinee
    record PatternMatch(BoundExpression head, BoundPattern pattern, List<LocalVariable> bindings, SourceSpan span)
            implements BoundCondition {

        public PatternMatch {
            bindings = List.copyOf(bindings);
        }

        @Override
        public BoundCondition withHead(BoundExpression head) {
            return new PatternMatch(head, pattern, bindings, span);
        }
    }

    /// The outcome of a mapped call a [ResultMatch] tests for.
    enum ResultVariant {
        /// The call returned.
        OK,
        /// The call threw a mapped exception.
        ERR
    }
}
