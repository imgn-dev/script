package be.imgn.script.internal.syntax;

/// The condition of an arm of an `if` (`docs/language/16-grammar-summary.md` 16): a `bool` expression, or
/// `let pattern = scrutinee`, which holds when the scrutinee matches the pattern (milestone 3 design 4.6).
public sealed interface IfCondition {

    SourceSpan span();

    /// The expression the condition evaluates: the `bool` expression, or the scrutinee of `if let`. It is a head
    /// expression, where a `{` at the outer level opens the arm's block.
    Expression head();

    /// A `bool` expression.
    record BooleanCondition(Expression head) implements IfCondition {

        @Override
        public SourceSpan span() {
            return head.span();
        }
    }

    /// `let pattern = head`.
    ///
    /// @param span the span from `let` to the end of the scrutinee
    record LetCondition(Pattern pattern, Expression head, SourceSpan span) implements IfCondition {}
}
