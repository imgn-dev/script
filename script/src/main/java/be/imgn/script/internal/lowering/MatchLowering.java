package be.imgn.script.internal.lowering;

import static be.imgn.script.internal.lowering.Completion.asStatement;
import static be.imgn.script.internal.lowering.Completion.completes;
import static java.util.Objects.requireNonNull;

import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.patterns.DecisionTree;
import be.imgn.script.internal.patterns.PatternResults;
import be.imgn.script.internal.semantics.BoundArm;
import be.imgn.script.internal.semantics.BoundBlock;
import be.imgn.script.internal.semantics.BoundCondition;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundIfArm;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.BoundStatement.LoweredMatch;
import be.imgn.script.internal.semantics.CollectionType;
import be.imgn.script.internal.semantics.ExpressionCompletion;
import be.imgn.script.internal.semantics.LocalVariable;
import be.imgn.script.internal.semantics.LocalVariable.LocalKind;
import be.imgn.script.internal.semantics.NeverType;
import be.imgn.script.internal.semantics.ResultType;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.syntax.SourceSpan;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.function.UnaryOperator;
import org.jspecify.annotations.Nullable;

/// Lowers each `match`, and each `if` with an `if let` condition, into a [LoweredMatch] over the decision tree the
/// pattern analysis built for it (milestone 4 design 7.7). A scrutinee that is a Java call mapping exceptions to
/// results is materialised into its `Result`'s scalars first ([ResultMaterialisation]).
///
/// - The scrutinee is evaluated once, before the tree, and its scalars are stored into hidden locals; a scalar that
///   is a read of a `let` variable, a parameter or a hidden local, which nothing can change while the tree runs, is
///   read directly instead. A scrutinee that cannot complete normally replaces the whole `match`, and for an `if
///   let` the rest of its `else if` chain, by its statement form.
/// - A `match` used as a value, and an `if` value with an `if let` condition, assign their value to result locals at
///   the end of each arm that completes normally (design 7.5, rule 7), one local even for a scalar type; when no arm
///   completes, they become their statement form.
/// - In an `else if` chain, an `if let` condition ends the `if` before it: the arms from it on become the `else`
///   block of the arms before, and its own `otherwise` is the rest of the chain, lowered the same way.
/// - What no path of the tree reaches is left out (see [LoweredMatch]), so that no dead code is emitted: an arm no
///   leaf takes, and the rows after a guard that cannot complete normally. The `match` then completes normally only
///   when a reached arm does, which can make code the checker counts as reachable unreachable; the [Lowerer] drops
///   that code too.
final class MatchLowering {

    /// The name of the hidden locals that hold the scrutinee; hidden variables are never shown.
    private static final String SCRUTINEE_NAME = "scrutinee";

    private final Lowerer lowerer;
    private final ScalarExpansion expansion;
    private final ResultLocals resultLocals;
    private final Layouts layouts;
    private final PatternResults patterns;

    MatchLowering(
            Lowerer lowerer,
            ScalarExpansion expansion,
            ResultLocals resultLocals,
            Layouts layouts,
            PatternResults patterns) {
        this.lowerer = lowerer;
        this.expansion = expansion;
        this.resultLocals = resultLocals;
        this.layouts = layouts;
        this.patterns = patterns;
    }

    /// Returns whether one of `arms` has a condition that a decision tree tests: an `if let`.
    static boolean hasPatternMatch(List<BoundIfArm> arms) {
        for (var arm : arms) {
            if (arm.condition() instanceof BoundCondition.PatternMatch) {
                return true;
            }
        }
        return false;
    }

    /// Lowers a `match` statement: a block that stores the scrutinee, then runs the lowered `match`.
    BoundStatement lowerStatement(BoundStatement.MatchStatement match) {
        var span = match.span();
        var never = neverScrutinee(match.scrutinee());
        if (never != null) {
            return new BoundStatement.BlockStatement(blockOf(never, false, span));
        }
        var tree = treeOf(match, span);
        var stored = storeScrutinee(match.scrutinee(), tree);
        if (!stored.completes()) {
            return new BoundStatement.BlockStatement(blockOf(stored.statements(), false, span));
        }
        var lowered = loweredMatch(
                match.scrutinee().type(), stored, tree, armsOf(match.arms()), null, this::lowerStatementArm, span);
        return new BoundStatement.BlockStatement(
                blockOf(withStatement(stored.statements(), lowered), lowered.completesNormally(), span));
    }

    /// Returns a `match` used as a value taken apart: its result locals, assigned by its arms.
    Expansion expandValue(BoundExpression.MatchValue match) {
        var span = match.span();
        var never = neverScrutinee(match.scrutinee());
        if (never != null) {
            return Expansion.never(never);
        }
        var tree = treeOf(match, span);
        var stored = storeScrutinee(match.scrutinee(), tree);
        if (!stored.completes()) {
            return Expansion.never(stored.statements());
        }
        var results = resultLocals.resultLocals(match.type(), span);
        var lowered = loweredMatch(
                match.scrutinee().type(),
                stored,
                tree,
                armsOf(match.arms()),
                null,
                body -> resultLocals.lowerBranch(body, results),
                span);
        return ResultLocals.withResults(
                results, withStatement(stored.statements(), lowered), lowered.completesNormally());
    }

    /// Lowers an `if` statement with an `if let` condition that [#hasPatternMatch] accepts.
    BoundStatement lowerIfStatement(BoundStatement.If ifStatement) {
        return lowerChain(ifStatement.arms(), ifStatement.elseBlock(), this::lowerStatementArm, ifStatement.span());
    }

    /// Returns an `if` value with an `if let` condition that [#hasPatternMatch] accepts taken apart, like a `match`
    /// value: its result locals, assigned by its branches.
    Expansion expandIfValue(BoundExpression.IfValue ifValue) {
        var results = resultLocals.resultLocals(ifValue.type(), ifValue.span());
        var chain = lowerChain(
                ifValue.arms(), ifValue.elseBlock(), block -> resultLocals.lowerBranch(block, results), ifValue.span());
        return ResultLocals.withResults(results, List.of(chain), chain.completesNormally());
    }

    /// Returns the statement form of `scrutinee` if it has the type `never`, else `null`: its patterns are never
    /// tested, so the pattern analysis built no tree for them, and the scrutinee alone replaces the `match`, or the
    /// rest of the `if let` chain, as any scrutinee that cannot complete normally does.
    private @Nullable List<BoundStatement> neverScrutinee(BoundExpression scrutinee) {
        if (scrutinee.type() != NeverType.NEVER) {
            return null;
        }
        return List.of(asStatement(lowerer.lowerExpression(scrutinee), scrutinee.span()));
    }

    /// Returns the tree the pattern analysis built for `node`, a bound `match` or `if let` condition, looked up by
    /// identity before lowering rebuilds anything.
    private DecisionTree treeOf(Object node, SourceSpan span) {
        var result = patterns.get(node);
        var tree = result == null ? null : result.tree();
        if (tree == null) {
            throw new IllegalStateException("no decision tree for the pattern match at " + span);
        }
        return tree;
    }

    /// Lowers an `if` chain with an `if let` condition, each branch lowered by `branch`: the arms before the first
    /// `if let` stay an `if`, whose `else` holds the lowered `if let`, whose `otherwise` holds the rest of the
    /// chain. The conditions are lowered first, in order, up to the first that cannot complete normally, which
    /// replaces itself and every arm after it; the chain is then built from its end.
    private BoundStatement lowerChain(
            List<BoundIfArm> arms, @Nullable BoundBlock elseBlock, UnaryOperator<BoundBlock> branch, SourceSpan span) {
        var heads = new ArrayList<ChainHead>();
        @Nullable BoundBlock tail = null;
        for (var arm : arms) {
            var head = lowerHead(arm);
            if (head instanceof Cut(var statements)) {
                tail = blockOf(statements, false, span);
                break;
            }
            heads.add(head);
        }
        if (tail == null && elseBlock != null) {
            tail = branch.apply(elseBlock);
        }
        var plainArms = new ArrayDeque<BoundIfArm>();
        for (var index = heads.size() - 1; index >= 0; index--) {
            switch (heads.get(index)) {
                case PlainHead(var condition, var block) ->
                    plainArms.addFirst(new BoundIfArm(condition, branch.apply(block)));
                case PatternHead pattern -> {
                    tail = patternBlock(pattern, ifBlockOf(plainArms, tail, span), branch);
                    plainArms.clear();
                }
                case Cut _ -> throw new IllegalStateException("a cut condition among the kept ones");
            }
        }
        if (!plainArms.isEmpty()) {
            return ifStatement(plainArms, tail, span);
        }
        return new BoundStatement.BlockStatement(requireNonNull(tail));
    }

    /// Lowers the condition of `arm`: an `if let` that a tree tests stores its scrutinee; any other condition is
    /// lowered as for an `if`. A condition that cannot complete normally is a [Cut].
    private ChainHead lowerHead(BoundIfArm arm) {
        if (arm.condition() instanceof BoundCondition.PatternMatch match) {
            return lowerPatternHead(match, arm.block());
        }
        var condition = lowerer.lowerCondition(arm.condition());
        var head = condition.head();
        if (!completes(head)) {
            return new Cut(List.of(asStatement(head, head.span())));
        }
        return new PlainHead(condition, arm.block());
    }

    /// Lowers the condition of an `if let` whose block is `block`: a tree that tests its stored scrutinee, or a [Cut]
    /// when the scrutinee cannot complete normally.
    private ChainHead lowerPatternHead(BoundCondition.PatternMatch match, BoundBlock block) {
        var never = neverScrutinee(match.head());
        if (never != null) {
            return new Cut(never);
        }
        var tree = treeOf(match, match.span());
        var stored = storeScrutinee(match.head(), tree);
        if (!stored.completes()) {
            return new Cut(stored.statements());
        }
        return new PatternHead(match, tree, stored, block);
    }

    /// Returns `otherwise` preceded by the `if` of `plainArms`, as a block; `otherwise` itself when there are none.
    private static @Nullable BoundBlock ifBlockOf(
            Deque<BoundIfArm> plainArms, @Nullable BoundBlock otherwise, SourceSpan span) {
        if (plainArms.isEmpty()) {
            return otherwise;
        }
        var ifStatement = ifStatement(plainArms, otherwise, span);
        return blockOf(List.of(ifStatement), ifStatement.completesNormally(), span);
    }

    private static BoundStatement.If ifStatement(
            Deque<BoundIfArm> plainArms, @Nullable BoundBlock otherwise, SourceSpan span) {
        var arms = List.copyOf(plainArms);
        var completes = ExpressionCompletion.ifCompletesNormally(arms, otherwise);
        return new BoundStatement.If(arms, otherwise, completes, span);
    }

    /// Returns the block that stores the scrutinee of the `if let` of `head` and runs its lowered match, whose block
    /// is arm 0 and whose `otherwise` is `otherwise`.
    private BoundBlock patternBlock(
            PatternHead head, @Nullable BoundBlock otherwise, UnaryOperator<BoundBlock> branch) {
        var condition = head.condition();
        var arm = new ArmSource(condition.bindings(), null, head.block());
        var lowered = loweredMatch(
                condition.head().type(), head.stored(), head.tree(), List.of(arm), otherwise, branch, condition.span());
        return blockOf(
                withStatement(head.stored().statements(), lowered), lowered.completesNormally(), condition.span());
    }

    /// Returns the lowered match of `tree` over the stored scrutinee, each arm's body lowered by `lowerArm` when a
    /// path reaches it.
    private LoweredMatch loweredMatch(
            Type scrutineeType,
            StoredScrutinee stored,
            DecisionTree tree,
            List<ArmSource> arms,
            @Nullable BoundBlock otherwise,
            UnaryOperator<BoundBlock> lowerArm,
            SourceSpan span) {
        var guards = new ArrayList<@Nullable BoundExpression>();
        for (var arm : arms) {
            var guard = arm.guard();
            guards.add(guard == null ? null : lowerer.lowerExpression(guard));
        }
        var reach = TreeReach.of(tree, guards, arms.size());
        var completes = reach.failReached() && (otherwise == null || otherwise.completesNormally());
        var lowered = new ArrayList<LoweredMatch.MatchArm>();
        for (var index = 0; index < arms.size(); index++) {
            if (!reach.leafReached(index)) {
                lowered.add(new LoweredMatch.MatchArm(List.of(), null, null));
                continue;
            }
            var arm = arms.get(index);
            var body = reach.bodyReached(index) ? lowerArm.apply(arm.body()) : null;
            completes |= body != null && body.completesNormally();
            lowered.add(new LoweredMatch.MatchArm(bindingsOf(arm.bindings()), guards.get(index), body));
        }
        var reachedOtherwise = reach.failReached() ? otherwise : null;
        return new LoweredMatch(scrutineeType, stored.scalars(), tree, lowered, reachedOtherwise, completes, span);
    }

    /// Returns each of `bindings` with the locals of its scalars, which its uses in the arm read too.
    private List<LoweredMatch.ArmBinding> bindingsOf(List<LocalVariable> bindings) {
        var armBindings = new ArrayList<LoweredMatch.ArmBinding>();
        for (var binding : bindings) {
            var scalars = Layouts.isCompound(binding.type()) ? expansion.scalarsOf(binding) : List.of(binding);
            armBindings.add(new LoweredMatch.ArmBinding(binding, scalars));
        }
        return armBindings;
    }

    /// Lowers the body of an arm of a `match` statement, or a block of an `if` statement: a body written as an
    /// expression is evaluated and its value discarded, a compound one scalar by scalar.
    private BoundBlock lowerStatementArm(BoundBlock body) {
        var value = body.value();
        var lowered = lowerer.lowerBody(body.statements(), value);
        var statements = new ArrayList<>(lowered.statements());
        if (value != null && Completion.endsNormally(statements)) {
            var frames = lowerer.collections().frames();
            var frame = frames.open(value.span());
            var discarded = Layouts.isCompound(value.type())
                    ? expansion.expand(value).discarded()
                    : List.of(asStatement(lowerer.lowerExpression(value), value.span()));
            statements.addAll(frames.closeStatements(frame, discarded));
            if (Completion.endsNormally(statements)) {
                statements.addAll(lowerer.releasesAfterValue(lowered, body.span()));
            }
        }
        var completesNormally = body.completesNormally() && Completion.endsNormally(statements);
        return new BoundBlock(statements, null, completesNormally, body.span());
    }

    /// Evaluates `scrutinee` once and returns the locals that hold its scalars, and the statements that store them;
    /// `tree` tests them.
    private StoredScrutinee storeScrutinee(BoundExpression scrutinee, DecisionTree tree) {
        if (Layouts.isCompound(scrutinee.type())) {
            return storeCompound(scrutinee, tree);
        }
        var lowered = scrutinee.type() instanceof CollectionType
                ? lowerer.collections().scrutinee(scrutinee)
                : lowerer.lowerExpression(scrutinee);
        var span = scrutinee.span();
        if (!completes(lowered)) {
            return new StoredScrutinee(List.of(asStatement(lowered, span)), List.of(), false);
        }
        var local = unchangingLocal(lowered);
        if (local != null) {
            return new StoredScrutinee(List.of(), List.of(local), true);
        }
        var hidden = new LocalVariable(SCRUTINEE_NAME, scrutinee.type(), LocalKind.HIDDEN, span);
        var declaration = new BoundStatement.VariableDeclaration(hidden, lowered, span);
        return new StoredScrutinee(List.of(declaration), List.of(hidden), true);
    }

    /// Stores a compound scrutinee: a mapped call materialises its error only if `tree` reads it.
    private StoredScrutinee storeCompound(BoundExpression scrutinee, DecisionTree tree) {
        var value = isMappedCall(scrutinee)
                ? expansion.materialise(scrutinee, ResultMaterialisation.readsError(tree))
                : expansion.expand(scrutinee);
        if (!value.completes()) {
            return new StoredScrutinee(value.prelude(), List.of(), false);
        }
        var span = scrutinee.span();
        var layoutScalars = layouts.layoutOf(scrutinee.type()).scalars();
        var statements = new ArrayList<>(value.prelude());
        var locals = new ArrayList<LocalVariable>();
        for (var index = 0; index < layoutScalars.size(); index++) {
            var scalar = value.scalars().get(index);
            var local = unchangingLocal(scalar);
            if (local == null) {
                local = new LocalVariable(
                        SCRUTINEE_NAME, layoutScalars.get(index).type(), LocalKind.HIDDEN, span);
                statements.add(new BoundStatement.VariableDeclaration(local, scalar, span));
            }
            locals.add(local);
        }
        return new StoredScrutinee(statements, locals, true);
    }

    /// Returns whether `scrutinee` is a call of a Java method or constructor that maps exceptions to results.
    private static boolean isMappedCall(BoundExpression scrutinee) {
        return (scrutinee instanceof BoundExpression.JavaCall || scrutinee instanceof BoundExpression.JavaNew)
                && scrutinee.type() instanceof ResultType;
    }

    /// Returns the local `scalar` reads, if it is a read of a local that nothing can assign while the tree runs: a
    /// `let` variable, a parameter or a hidden local, as [Purity#isPure] reads them; else `null`.
    private static @Nullable LocalVariable unchangingLocal(BoundExpression scalar) {
        if (scalar instanceof BoundExpression.LocalRead read && Purity.isPure(read)) {
            return read.variable();
        }
        return null;
    }

    private static List<ArmSource> armsOf(List<BoundArm> arms) {
        var sources = new ArrayList<ArmSource>();
        for (var arm : arms) {
            sources.add(new ArmSource(arm.bindings(), arm.guard(), arm.body()));
        }
        return sources;
    }

    private static List<BoundStatement> withStatement(List<BoundStatement> statements, BoundStatement last) {
        var all = new ArrayList<>(statements);
        all.add(last);
        return all;
    }

    private static BoundBlock blockOf(List<BoundStatement> statements, boolean completesNormally, SourceSpan span) {
        return new BoundBlock(statements, null, completesNormally, span);
    }

    /// The scrutinee of a match, stored for its tree.
    ///
    /// @param statements the statements that evaluate it and store it in hidden locals; when it cannot complete
    ///     normally, its statement form
    /// @param scalars the locals that hold its scalars, in layout order; none when it cannot complete normally
    /// @param completes whether evaluating it can complete normally
    private record StoredScrutinee(List<BoundStatement> statements, List<LocalVariable> scalars, boolean completes) {}

    /// An arm before lowering: the variables its pattern binds, its guard, its body.
    private record ArmSource(
            List<LocalVariable> bindings, @Nullable BoundExpression guard, BoundBlock body) {}

    /// The lowered condition of an arm of an `if` chain.
    private sealed interface ChainHead {}

    /// A condition the `if` itself tests, lowered, with its arm's block not yet lowered.
    private record PlainHead(BoundCondition condition, BoundBlock block) implements ChainHead {}

    /// An `if let` that a tree tests, its scrutinee stored, with its arm's block not yet lowered.
    private record PatternHead(
            BoundCondition.PatternMatch condition, DecisionTree tree, StoredScrutinee stored, BoundBlock block)
            implements ChainHead {}

    /// A condition that cannot complete normally: its statement form, which replaces it and the arms after it.
    private record Cut(List<BoundStatement> statements) implements ChainHead {}

    /// What the paths of a decision tree reach (milestone 4 design 7.7): the leaves of each arm, the body of each
    /// arm, through a leaf without guard or one whose guard can complete normally, and a failed match. The rows
    /// after a guard that cannot complete normally are never tried.
    private static final class TreeReach {

        private final boolean[] leaves;
        private final boolean[] bodies;
        private boolean failReached;

        private TreeReach(int armCount) {
            this.leaves = new boolean[armCount];
            this.bodies = new boolean[armCount];
        }

        static TreeReach of(DecisionTree tree, List<@Nullable BoundExpression> guards, int armCount) {
            var reach = new TreeReach(armCount);
            Deque<DecisionTree> pending = new ArrayDeque<>();
            pending.push(tree);
            while (!pending.isEmpty()) {
                switch (pending.pop()) {
                    case DecisionTree.Leaf leaf -> {
                        reach.leaves[leaf.arm()] = true;
                        reach.bodies[leaf.arm()] = true;
                    }
                    case DecisionTree.GuardLeaf leaf -> {
                        reach.leaves[leaf.arm()] = true;
                        var guard = guards.get(leaf.arm());
                        if (guard == null || completes(guard)) {
                            reach.bodies[leaf.arm()] = true;
                            pending.push(leaf.otherwise());
                        }
                    }
                    case DecisionTree.Fail _ -> reach.failReached = true;
                    case DecisionTree node -> {
                        for (var child : node.children()) {
                            pending.push(child);
                        }
                    }
                }
            }
            return reach;
        }

        boolean failReached() {
            return failReached;
        }

        boolean leafReached(int arm) {
            return leaves[arm];
        }

        boolean bodyReached(int arm) {
            return bodies[arm];
        }
    }
}
