package be.imgn.script.internal.semantics;

import be.imgn.script.internal.syntax.SourceSpan;
import java.util.List;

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

    /// A `bool` expression: the arm is taken when it is `true`.
    record BooleanCondition(BoundExpression head) implements BoundCondition {

        @Override
        public BoundCondition withHead(BoundExpression head) {
            return new BooleanCondition(head);
        }
    }

    /// `if let pattern = head` (milestone 4 design 4.5): the arm is taken when the value of `head` matches
    /// `pattern`. Milestone 3's forms are such patterns: a name or `_` over a nullable value is a top-level
    /// non-null test (design 4.3), and `Ok(p)` or `Err(p)` over a call that maps exceptions to results is a
    /// variant pattern of its `Result`.
    ///
    /// @param head the scrutinee, a mapped Java call included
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
}
