package be.imgn.script.internal.semantics;

import be.imgn.script.internal.syntax.Block;
import be.imgn.script.internal.syntax.Expression;
import be.imgn.script.internal.syntax.Statement;

/// Finds the `wait` statements of a block's syntax (milestone 10 design 4.4): whether a loop's body can suspend is
/// decided from the syntax, before the body is bound, since a loop that can suspend declares its element variable
/// otherwise. It looks through the statements' blocks and the blocks of `if`, `match` and block expressions, at any
/// depth, but not into lambdas: a `wait` there is an error of its own (E0313), as is one inside an expression, which
/// it may count. The `wait` whose result a `let`, a `var` or an assignment takes is a `wait` statement too.
final class WaitFinder {

    private WaitFinder() {}

    /// Returns whether `block` holds a `wait` statement.
    static boolean holdsWait(Block block) {
        for (var statement : block.statements()) {
            if (holdsWait(statement)) {
                return true;
            }
        }
        var trailing = block.trailingExpression();
        return trailing != null && holdsWait(trailing);
    }

    private static boolean holdsWait(Statement statement) {
        return switch (statement) {
            case Statement.WaitStatement _, Statement.WaitUntilStatement _ -> true;
            case Statement.BlockStatement block -> holdsWait(block.block());
            case Statement.IfStatement ifStatement -> holdsWait(ifStatement.ifExpression());
            case Statement.MatchStatement match -> holdsWait(match.match());
            case Statement.WhileStatement whileStatement -> holdsWait(whileStatement.body());
            case Statement.ForStatement forStatement -> holdsWait(forStatement.body());
            case Statement.ExpressionStatement expression -> holdsWait(expression.expression());
            case Statement.VariableDeclaration declaration -> isWait(declaration.initializer());
            case Statement.Assignment assignment -> isWait(assignment.value());
            default -> false;
        };
    }

    /// Returns whether `expression`, an expression standing as a statement or a block's value, holds a `wait`
    /// statement in its blocks.
    private static boolean holdsWait(Expression expression) {
        return switch (expression) {
            case Expression.BlockExpression block -> holdsWait(block.block());
            case Expression.ParenthesizedExpression parenthesized -> holdsWait(parenthesized.inner());
            case Expression.IfExpression ifExpression -> {
                for (var arm : ifExpression.arms()) {
                    if (holdsWait(arm.block())) {
                        yield true;
                    }
                }
                var elseBlock = ifExpression.elseBlock();
                yield elseBlock != null && holdsWait(elseBlock);
            }
            case Expression.MatchExpression match -> {
                for (var arm : match.arms()) {
                    if (holdsWait(arm.body())) {
                        yield true;
                    }
                }
                yield false;
            }
            default -> false;
        };
    }

    /// Returns whether `value`, the value of a declaration or an assignment, is a `wait`, whose result it takes
    /// (milestone 10 design 2.3).
    private static boolean isWait(Expression value) {
        return ExpressionBinder.withoutParentheses(value) instanceof Expression.WaitExpression;
    }
}
