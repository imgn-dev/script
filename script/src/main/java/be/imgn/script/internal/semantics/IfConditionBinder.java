package be.imgn.script.internal.semantics;

import be.imgn.script.internal.syntax.Block;
import be.imgn.script.internal.syntax.IfCondition;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/// Binds the conditions of `if` arms: a `bool` expression, or `let pattern = scrutinee` (milestone 3 design 4.6,
/// milestone 4 design 4.5), whose bindings are declared for the arm's block only. The statement and expression
/// binders bind an arm in two calls, [#bind(IfCondition)] then [#bindBlock(BoundCondition, Block, Function)], so that
/// each can note in between what the condition means for the reachability of the block.
final class IfConditionBinder {

    private final BindingContext context;
    private final ExpressionBinder expressions;
    private final PatternBinder patterns;

    IfConditionBinder(BindingContext context, ExpressionBinder expressions) {
        this.context = context;
        this.expressions = expressions;
        this.patterns = new PatternBinder(context);
    }

    /// Binds the condition of an arm. The variables an `if let` binds are created here but declared by
    /// [#bindBlock(BoundCondition, Block, Function)], so that the scrutinee cannot see them: `if let hero = hero`
    /// reads an outer `hero`.
    BoundCondition bind(IfCondition condition) {
        return switch (condition) {
            case IfCondition.BooleanCondition booleanCondition ->
                new BoundCondition.BooleanCondition(
                        context.requireType(expressions.bindValue(booleanCondition.head()), BuiltinType.BOOL));
            case IfCondition.LetCondition letCondition -> bindLet(letCondition);
        };
    }

    /// Binds the block of an arm whose condition is `condition` with `blockBinder`, in a scope of its own where the
    /// variables the condition binds, if any, are declared.
    BoundBlock bindBlock(BoundCondition condition, Block block, Function<Block, BoundBlock> blockBinder) {
        if (!bindsVariables(condition)) {
            return blockBinder.apply(block);
        }
        context.enterScope();
        try {
            declareBindings(condition);
            return blockBinder.apply(block);
        } finally {
            context.exitScope();
        }
    }

    /// Binds the block of an arm of an `if` used as a value, whose condition is `condition`, as
    /// [#bindBlock(BoundCondition, Block, Function)] does, where a value of type `expected` is expected, if not
    /// `null` ([StatementBinder#bindValueBlock(Block, Type)]).
    BoundBlock bindValueBlock(BoundCondition condition, Block block, @Nullable Type expected) {
        if (!bindsVariables(condition)) {
            return expressions.statements().bindValueBlock(block, expected);
        }
        context.enterScope();
        try {
            declareBindings(condition);
            return expressions.statements().bindValueBlock(block, expected);
        } finally {
            context.exitScope();
        }
    }

    private static boolean bindsVariables(BoundCondition condition) {
        return condition instanceof BoundCondition.PatternMatch match
                && !match.bindings().isEmpty();
    }

    /// Declares the variables `condition` binds in the current scope, which were checked to be declarable when its
    /// pattern was bound.
    private void declareBindings(BoundCondition condition) {
        if (condition instanceof BoundCondition.PatternMatch match) {
            for (var binding : match.bindings()) {
                context.scope().declare(binding);
            }
        }
    }

    /// Binds `let pattern = scrutinee` (milestone 4 design 4.5) with [PatternBinder], in a scope of its own. The
    /// scrutinee must have a value, or be a call that maps exceptions to results, whose `Result` the pattern
    /// matches wherever the call stands (lowering spills what is pending on the operand stack before the call).
    /// Milestone 3's forms keep their meaning (design 4.3): a name or `_` over a nullable value matches only a
    /// non-null value, and `Ok` or `Err` around a name or `_` over a mapped call tests its outcome. Whether the
    /// pattern can fail (E0247) is checked by the pattern analysis, after binding.
    private BoundCondition bindLet(IfCondition.LetCondition letCondition) {
        var scrutinee = expressions.bindScrutinee(letCondition.head());
        var head = MappedCalls.isMappedCall(scrutinee) ? scrutinee : context.requireValue(scrutinee);
        context.enterScope();
        try {
            var bound = patterns.bind(letCondition.pattern(), head.type());
            return new BoundCondition.PatternMatch(head, bound.pattern(), bound.bindings(), letCondition.span());
        } finally {
            context.exitScope();
        }
    }
}
