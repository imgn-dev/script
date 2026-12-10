package be.imgn.script.internal.lowering;

import static be.imgn.script.internal.lowering.Completion.asStatement;
import static be.imgn.script.internal.lowering.Completion.completes;

import be.imgn.script.internal.patterns.BindingSource;
import be.imgn.script.internal.patterns.DecisionTree;
import be.imgn.script.internal.patterns.Occurrence;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.BuiltinVariants;
import be.imgn.script.internal.semantics.LocalVariable;
import be.imgn.script.internal.semantics.LocalVariable.LocalKind;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/// Lowers a call of a Java method or constructor that maps exceptions to results, whose value is used, into the
/// scalars of its `Result` (milestone 4 design 7.8): the statement [BoundStatement.MaterialisedCall] stores them into
/// hidden locals, which the value is then made of, as a value block `{ MaterialisedCall(call, r…); r }` would be.
/// The call allocates nothing: its normal path and its handler write the scalars directly.
///
/// The [Spiller] then moves the statement out of any value block to the statement list where it is evaluated, so
/// that the call runs on an empty operand stack, where its handler resumes.
final class ResultMaterialisation {

    /// The name of the hidden local whose scalar locals hold a materialised `Result`, such as `result$tag`.
    private static final String RESULT_NAME = "result";

    private final Lowerer lowerer;
    private final ScalarExpansion expansion;

    ResultMaterialisation(Lowerer lowerer, ScalarExpansion expansion) {
        this.lowerer = lowerer;
        this.expansion = expansion;
    }

    /// Returns `call`, a mapped Java call, taken apart: its operands lowered, then the materialised call into fresh
    /// hidden locals, whose reads are its scalars; its error is stored only if `errorRead`. When an operand cannot
    /// complete normally, the call is never made: only its operands up to that one remain.
    Expansion expand(BoundExpression call, boolean errorRead) {
        var lowered = lowerer.lowerExpression(call);
        var span = call.span();
        if (!completes(lowered)) {
            return Expansion.never(List.of(asStatement(lowered, span)));
        }
        var result = new LocalVariable(RESULT_NAME, call.type(), LocalKind.HIDDEN, span);
        var targets = expansion.scalarsOf(result);
        var reads = new ArrayList<BoundExpression>();
        for (var target : targets) {
            reads.add(new BoundExpression.LocalRead(target, span));
        }
        var materialised = new BoundStatement.MaterialisedCall(lowered, targets, errorRead, span);
        return new Expansion(List.of(materialised), reads, true);
    }

    /// Returns whether `tree`, a decision tree over a `Result`, reads its error: a test of a value inside `Err`, or
    /// a binding of the error, of a value inside it, or of the whole `Result`.
    static boolean readsError(DecisionTree tree) {
        Deque<DecisionTree> pending = new ArrayDeque<>();
        pending.push(tree);
        while (!pending.isEmpty()) {
            var node = pending.pop();
            if ((node instanceof DecisionTree.Test test && isInError(test.occurrence())) || bindsError(node)) {
                return true;
            }
            node.children().forEach(pending::push);
        }
        return false;
    }

    private static boolean bindsError(DecisionTree node) {
        var bindings = switch (node) {
            case DecisionTree.Leaf leaf -> leaf.bindings();
            case DecisionTree.GuardLeaf leaf -> leaf.bindings();
            default -> List.<BindingSource>of();
        };
        for (var binding : bindings) {
            var occurrence = binding.occurrence();
            if (occurrence.path().isEmpty() || isInError(occurrence)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isInError(Occurrence occurrence) {
        var path = occurrence.path();
        return !path.isEmpty()
                && path.getFirst() instanceof Occurrence.VariantField field
                && field.tag() == BuiltinVariants.ERR_TAG;
    }
}
