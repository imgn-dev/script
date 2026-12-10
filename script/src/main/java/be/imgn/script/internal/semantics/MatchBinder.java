package be.imgn.script.internal.semantics;

import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.syntax.Expression;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// Binds `match` (milestone 4 design 4.4), used as a value or as a statement.
///
/// Each arm's pattern is bound against the scrutinee's type; the variables it binds are immutable locals in scope in
/// the arm's guard, which must be a `bool`, and in its body. As a value, the arms' values have one type under the
/// rules of an `if` (E0211), and take their expected type as an `if`'s branches do; as a statement, an arm body
/// written as a block is a statement block, and one written as an expression may have any value.
///
/// The arms and guards of a `match` run where the `match` stands, so where the operand stack is not empty they are
/// such places too (milestone 3 design 6.3).
final class MatchBinder {

    /// How the type mismatch of the arms of a `match` (E0211) names the construct and its parts.
    private static final String MATCH_KEYWORD = "match";

    private static final String MATCH_PARTS = "arms";

    private final BindingContext context;
    private final ExpressionBinder expressions;
    private final PatternBinder patterns;

    MatchBinder(BindingContext context, ExpressionBinder expressions) {
        this.context = context;
        this.expressions = expressions;
        this.patterns = new PatternBinder(context);
    }

    /// Binds a `match` used as a value, where a value of type `expected` is expected, if not `null`. Without arms, it
    /// has type `never`.
    BoundExpression bindValue(Expression.MatchExpression match, @Nullable Type expected) {
        var scrutinee = bindScrutinee(match);
        if (scrutinee == null) {
            return new BoundExpression.ErrorExpression(match.span());
        }
        var heads = bindHeads(match.arms(), scrutinee.type());
        var bodies = expressions.bindBranches(new ArmBodies(match.arms(), heads), expected);
        var type = bodies.isEmpty() ? NeverType.NEVER : expressions.commonType(bodies, MATCH_KEYWORD, MATCH_PARTS);
        if (type == null) {
            return new BoundExpression.ErrorExpression(match.span());
        }
        return new BoundExpression.MatchValue(scrutinee, armsOf(match.arms(), heads, bodies), type, match.span());
    }

    /// Binds a `match` used as a statement. The arms after a scrutinee that cannot complete normally are
    /// unreachable, as the blocks of an `if` are after such a condition.
    BoundStatement bindStatement(Expression.MatchExpression match) {
        var scrutinee = bindScrutinee(match);
        if (scrutinee == null) {
            return new BoundStatement.ExpressionStatement(
                    new BoundExpression.ErrorExpression(match.span()), match.span());
        }
        var reachable = context.reachable();
        try {
            if (!ExpressionCompletion.completesNormally(scrutinee)) {
                context.setReachable(false);
            }
            var heads = bindHeads(match.arms(), scrutinee.type());
            var bodies = new ArrayList<BoundBlock>();
            for (var index = 0; index < heads.size(); index++) {
                bodies.add(bindStatementBody(match.arms().get(index), heads.get(index)));
            }
            var arms = armsOf(match.arms(), heads, bodies);
            var completesNormally = ExpressionCompletion.matchCompletesNormally(scrutinee, arms);
            return new BoundStatement.MatchStatement(scrutinee, arms, completesNormally, match.span());
        } finally {
            context.setReachable(reachable);
        }
    }

    /// Binds the scrutinee of `match`, which must have a value. A call that maps exceptions to results is a valid
    /// scrutinee (not E0248), but its patterns are not bound until such calls are lowered as values: each arm's
    /// pattern is reported (E0246), and `null` returned.
    private @Nullable BoundExpression bindScrutinee(Expression.MatchExpression match) {
        var scrutinee = expressions.bindScrutinee(match.scrutinee());
        if (MappedCalls.isMappedCall(scrutinee)) {
            for (var arm : match.arms()) {
                context.report(
                        DiagnosticCode.PATTERN_NOT_SUPPORTED, arm.pattern().span());
            }
            return null;
        }
        return context.requireValue(scrutinee);
    }

    /// Binds the pattern and the guard of each arm, against a scrutinee of type `scrutineeType`.
    private List<ArmHead> bindHeads(List<Expression.MatchArm> arms, Type scrutineeType) {
        var heads = new ArrayList<ArmHead>();
        for (var arm : arms) {
            heads.add(bindHead(arm, scrutineeType));
        }
        return heads;
    }

    /// Binds the pattern of `arm`, in a scope of its own where its bindings are declared for its guard.
    private ArmHead bindHead(Expression.MatchArm arm, Type scrutineeType) {
        context.enterScope();
        try {
            var pattern = patterns.bind(arm.pattern(), scrutineeType);
            declare(pattern.bindings());
            var guardSyntax = arm.guard();
            var guard = guardSyntax == null
                    ? null
                    : context.requireType(expressions.bindValue(guardSyntax), BuiltinType.BOOL);
            return new ArmHead(pattern, guard);
        } finally {
            context.exitScope();
        }
    }

    /// Binds the body of `arm`, whose pattern and guard are `head`, used as a value where a value of type `expected`
    /// is expected, if not `null`.
    private BoundBlock bindValueBody(Expression.MatchArm arm, ArmHead head, @Nullable Type expected) {
        context.enterScope();
        try {
            declare(head.pattern().bindings());
            return bodyAsValue(arm.body(), expected);
        } finally {
            context.exitScope();
        }
    }

    /// Binds the body of `arm`, whose pattern and guard are `head`, in a `match` used as a statement: a block as a
    /// statement block, any other expression as a value, which may have any type.
    private BoundBlock bindStatementBody(Expression.MatchArm arm, ArmHead head) {
        context.enterScope();
        try {
            declare(head.pattern().bindings());
            return arm.body() instanceof Expression.BlockExpression block
                    ? expressions.statements().bindStatementBlock(block.block())
                    : bodyAsValue(arm.body(), null);
        } finally {
            context.exitScope();
        }
    }

    /// Binds `body`, an arm's body, as a value block: the block it is, or a block without statements whose value it
    /// is.
    private BoundBlock bodyAsValue(Expression body, @Nullable Type expected) {
        if (body instanceof Expression.BlockExpression block) {
            return expressions.statements().bindValueBlock(block.block(), expected);
        }
        var value = expressions.bind(body, expected);
        return new BoundBlock(List.of(), value, ExpressionCompletion.completesNormally(value), body.span());
    }

    /// Declares the variables of a pattern, already checked to be declarable, in the current scope.
    private void declare(List<LocalVariable> bindings) {
        for (var binding : bindings) {
            context.scope().declare(binding);
        }
    }

    private static List<BoundArm> armsOf(List<Expression.MatchArm> arms, List<ArmHead> heads, List<BoundBlock> bodies) {
        var bound = new ArrayList<BoundArm>();
        for (var index = 0; index < arms.size(); index++) {
            var head = heads.get(index);
            bound.add(new BoundArm(
                    head.pattern().pattern(),
                    head.guard(),
                    bodies.get(index),
                    head.pattern().bindings(),
                    arms.get(index).span()));
        }
        return bound;
    }

    /// The pattern and guard of an arm, bound before its body.
    private record ArmHead(
            PatternBinder.Result pattern, @Nullable BoundExpression guard) {}

    /// The bodies of the arms of a `match` used as a value, each in the scope of its pattern's bindings.
    private final class ArmBodies implements ValueBranches {

        private final List<Expression.MatchArm> arms;
        private final List<ArmHead> heads;

        ArmBodies(List<Expression.MatchArm> arms, List<ArmHead> heads) {
            this.arms = arms;
            this.heads = heads;
        }

        @Override
        public int count() {
            return arms.size();
        }

        @Override
        public boolean needsExpectedType(int index) {
            return expressions.variants().needsExpectedType(arms.get(index).body());
        }

        @Override
        public BoundBlock bind(int index, @Nullable Type expected) {
            return bindValueBody(arms.get(index), heads.get(index), expected);
        }
    }
}
