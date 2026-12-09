package be.imgn.script.internal.semantics;

import be.imgn.script.internal.syntax.SourceSpan;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// A statement of the bound tree.
///
/// Each statement knows whether it completes normally (design 4): whether running it can reach the next statement.
/// The code generator relies on it to emit no jump that could never run and no label that nothing reaches.
///
/// The nodes are grouped in families ([Store], [Looping], [Jump]) so that a stage can dispatch on a handful of cases.
public sealed interface BoundStatement {

    SourceSpan span();

    boolean completesNormally();

    /// A statement that stores a value in a variable.
    sealed interface Store extends BoundStatement {

        LocalVariable variable();

        /// The value stored; the statement completes normally when it does.
        BoundExpression value();

        @Override
        default boolean completesNormally() {
            return ExpressionCompletion.completesNormally(value());
        }
    }

    /// A loop.
    sealed interface Looping extends BoundStatement {

        LoopTarget target();
    }

    /// A statement that jumps: it never completes normally.
    sealed interface Jump extends BoundStatement {

        @Override
        default boolean completesNormally() {
            return false;
        }
    }

    /// An expression whose value, if any, is discarded.
    record ExpressionStatement(BoundExpression expression, SourceSpan span) implements BoundStatement {

        @Override
        public boolean completesNormally() {
            return ExpressionCompletion.completesNormally(expression);
        }
    }

    /// `let` or `var`: declares the variable and stores its initial value.
    record VariableDeclaration(LocalVariable variable, BoundExpression initializer, SourceSpan span) implements Store {

        @Override
        public BoundExpression value() {
            return initializer;
        }
    }

    /// `variable = value;`.
    record Assignment(LocalVariable variable, BoundExpression value, SourceSpan span) implements Store {}

    /// `variable op= value;`, which lowering turns into an [Assignment] of a [BoundExpression.Binary].
    ///
    /// @param operatorSpan the span of the operator token, where a trap of the operation is reported
    record CompoundAssignment(
            LocalVariable variable,
            BoundBinaryOperator operator,
            BoundExpression value,
            SourceSpan operatorSpan,
            SourceSpan span)
            implements Store {}

    /// An `if` used as a statement; its blocks are statement blocks, and it may have no `else`.
    record If(List<BoundIfArm> arms, @Nullable BoundBlock elseBlock, boolean completesNormally, SourceSpan span)
            implements BoundStatement {

        public If {
            arms = List.copyOf(arms);
        }
    }

    /// A block used as a statement.
    record BlockStatement(BoundBlock block) implements BoundStatement {

        @Override
        public SourceSpan span() {
            return block.span();
        }

        @Override
        public boolean completesNormally() {
            return block.completesNormally();
        }
    }

    /// `while condition { body }`, which lowering turns into a [Loop].
    ///
    /// @param constantTrue whether the condition is a constant `true`, which makes the loop end only through a
    ///     `break`
    record While(
            LoopTarget target,
            BoundExpression condition,
            BoundBlock body,
            boolean constantTrue,
            boolean completesNormally,
            SourceSpan span)
            implements Looping {}

    /// `for variable in start..end { body }`, or `start..=end` when `inclusive`, which lowering turns into a [Loop].
    /// A `for` loop completes normally when its bounds do, since its range may be empty (design 4).
    record For(
            LoopTarget target,
            LocalVariable variable,
            BoundExpression start,
            BoundExpression end,
            boolean inclusive,
            BoundBlock body,
            SourceSpan span)
            implements Looping {

        @Override
        public boolean completesNormally() {
            return ExpressionCompletion.completesNormally(start) && ExpressionCompletion.completesNormally(end);
        }
    }

    /// The loop every script loop is lowered to: while the condition holds (forever without one), run the body, then
    /// the step. `continue` goes to the step.
    ///
    /// @param condition the condition tested before each iteration, or `null` for a loop that ends only through a
    ///     `break`
    /// @param step statements run after the body and after each `continue`
    record Loop(
            LoopTarget target,
            @Nullable BoundExpression condition,
            BoundBlock body,
            List<BoundStatement> step,
            boolean completesNormally,
            SourceSpan span)
            implements Looping {

        public Loop {
            step = List.copyOf(step);
        }
    }

    /// `return;` or `return value;`.
    record Return(@Nullable BoundExpression value, SourceSpan span) implements Jump {}

    record Break(LoopTarget target, SourceSpan span) implements Jump {}

    record Continue(LoopTarget target, SourceSpan span) implements Jump {}
}
