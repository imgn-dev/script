package be.imgn.script.internal.syntax;

import org.jspecify.annotations.Nullable;

/// A statement of the syntax tree.
public sealed interface Statement extends TopLevelItem {

    /// An expression followed by `;`.
    record ExpressionStatement(Expression expression, SourceSpan span) implements Statement {}

    /// `let` or `var` with a name, an optional type and an initialiser. A declaration whose initialiser could not be
    /// parsed keeps an [Expression.ErrorExpression], so that its name is still declared and its uses report nothing
    /// more.
    ///
    /// @param mutable whether the variable was declared with `var`
    record VariableDeclaration(
            boolean mutable,
            String name,
            SourceSpan nameSpan,
            @Nullable TypeSyntax type,
            Expression initializer,
            SourceSpan span)
            implements Statement {}

    /// `let _ = value;` (milestone 4 design 3.3): evaluates the value and discards it, whatever it is.
    record DiscardStatement(Expression value, SourceSpan span) implements Statement {}

    /// `const` with a name, an optional type and an initialiser, at the top level or in a block (design 3.2). As for
    /// a variable, a declaration whose initialiser could not be parsed keeps an [Expression.ErrorExpression].
    record ConstantDeclaration(
            String name, SourceSpan nameSpan, @Nullable TypeSyntax type, Expression initializer, SourceSpan span)
            implements Statement {}

    /// `target = value;` or a compound assignment such as `target += value;`.
    record Assignment(
            Expression target, AssignmentOperator operator, SourceSpan operatorSpan, Expression value, SourceSpan span)
            implements Statement {}

    /// An `if` that starts a statement.
    record IfStatement(Expression.IfExpression ifExpression) implements Statement {

        @Override
        public SourceSpan span() {
            return ifExpression.span();
        }
    }

    /// A `match` that starts a statement, which needs no `;`, as an `if` statement.
    record MatchStatement(Expression.MatchExpression match) implements Statement {

        @Override
        public SourceSpan span() {
            return match.span();
        }
    }

    record WhileStatement(Expression condition, Block body, SourceSpan span) implements Statement {}

    /// `for name in iterable { body }`; the checker requires the iterable to be a range.
    record ForStatement(String variableName, SourceSpan nameSpan, Expression iterable, Block body, SourceSpan span)
            implements Statement {}

    record BreakStatement(SourceSpan span) implements Statement {}

    record ContinueStatement(SourceSpan span) implements Statement {}

    /// `return;` or `return value;`.
    record ReturnStatement(@Nullable Expression value, SourceSpan span) implements Statement {}

    /// A block that starts a statement.
    record BlockStatement(Block block) implements Statement {

        @Override
        public SourceSpan span() {
            return block.span();
        }
    }
}
