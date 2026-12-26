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
    /// @param exported whether `export` precedes it, which only a module variable's declaration may have
    ///     (milestone 6 design 6.1); its span then starts at the `export`
    /// @param published whether `export global` precedes it, which publishes it into the global scope (milestone 6
    ///     design 7.2); a published declaration is exported too
    /// @param mutable whether the variable was declared with `var`
    record VariableDeclaration(
            boolean exported,
            boolean published,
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
    ///
    /// @param exported whether `export` precedes it, which only a top-level constant's declaration may have
    ///     (milestone 6 design 6.1); its span then starts at the `export`
    /// @param published whether `export global` precedes it, which publishes it into the global scope (milestone 6
    ///     design 7.2); a published declaration is exported too
    record ConstantDeclaration(
            boolean exported,
            boolean published,
            String name,
            SourceSpan nameSpan,
            @Nullable TypeSyntax type,
            Expression initializer,
            SourceSpan span)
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

    /// `for name in iterable { body }`, or `for index, name in iterable { body }`, either name possibly after `var`
    /// (milestone 5 design 1.5): a range
    /// takes one name, an array or a list the element's and, before it, the index's.
    ///
    /// @param index the name of the index variable, or `null` when only one name is written
    /// @param element the name of the variable of each element, or of each value of a range
    record ForStatement(@Nullable LoopName index, LoopName element, Expression iterable, Block body, SourceSpan span)
            implements Statement {}

    /// A name of a `for` loop variable, or `_`, which takes no variable.
    ///
    /// @param name the name, or `null` for `_`
    /// @param alias whether `var` precedes it: the element of a `for var` loop is an alias (milestone 5 design 3.1)
    /// @param span where it is written, `var` included
    record LoopName(@Nullable String name, boolean alias, SourceSpan span) {}

    record BreakStatement(SourceSpan span) implements Statement {}

    record ContinueStatement(SourceSpan span) implements Statement {}

    /// `return;` or `return value;`.
    record ReturnStatement(@Nullable Expression value, SourceSpan span) implements Statement {}

    /// `wait next;`, `wait operand;` or `wait count ticks;` (milestone 10 design 2.3): suspends a coroutine. `next`
    /// is a contextual word: `wait next;` is the tick form when `next` is followed by `;`; so are the words
    /// "ticks" and "tick" after an operand.
    ///
    /// @param operand what is waited for: the seconds, a handle, a coroutine call or a count of ticks; `null` for
    ///     `wait next;`
    /// @param ticks whether the operand is a count of ticks, followed by the word "ticks" or "tick"
    record WaitStatement(@Nullable Expression operand, boolean ticks, SourceSpan span) implements Statement {}

    /// `wait until condition;` (milestone 10 design 2.3): suspends a coroutine until `condition` holds, tested
    /// at once and then at each tick. `until` is a contextual word: `wait until` is this form unless `;`
    /// follows `until`.
    ///
    /// @param condition the condition, a `bool`
    record WaitUntilStatement(Expression condition, SourceSpan span) implements Statement {}

    /// A block that starts a statement.
    record BlockStatement(Block block) implements Statement {

        @Override
        public SourceSpan span() {
            return block.span();
        }
    }
}
