package be.imgn.script.internal.lowering;

import static be.imgn.script.internal.lowering.Completion.asStatement;

import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.LocalVariable;
import be.imgn.script.internal.semantics.LocalVariable.LocalKind;
import be.imgn.script.internal.semantics.Type;
import java.util.ArrayList;
import java.util.List;

/// The scalars of the operands of one operation, gathered left to right (milestone 4 design 7.5, rule 1): a call's
/// arguments, a construction's initialisers, the two sides of an equality, the target of a field read.
///
/// The result runs its prelude, then evaluates its scalars in order. When an operand has a prelude of its own, the
/// scalars gathered before it that are not pure are first stored in hidden variables, so that they are evaluated
/// before that prelude runs, as the source order requires. An operation that evaluates the scalars in another order
/// stores them all first with [#storeImpureScalars()].
final class ScalarOperands {

    /// The name of the hidden variables that hold operands; hidden variables are never shown, so it is only for
    /// reading lowered trees.
    private static final String HIDDEN_NAME = "operand";

    private final List<BoundStatement> prelude = new ArrayList<>();
    private final List<BoundExpression> scalars = new ArrayList<>();

    /// The type of each scalar: that of its slot in the layout, which a hidden variable holding it takes.
    private final List<Type> types = new ArrayList<>();

    private boolean completes = true;

    /// Adds the scalars of `operand`, an expansion whose scalars have the types `scalarTypes`. Once an operand
    /// cannot complete normally, the operands after it are never evaluated and are not added.
    void add(Expansion operand, List<Type> scalarTypes) {
        if (!completes) {
            return;
        }
        if (!operand.completes()) {
            endWith(operand.prelude());
            return;
        }
        if (!operand.prelude().isEmpty()) {
            storeImpureScalars();
            prelude.addAll(operand.prelude());
        }
        scalars.addAll(operand.scalars());
        types.addAll(scalarTypes);
    }

    /// Adds `scalar`, a lowered operand of a scalar type `type`.
    void addScalar(BoundExpression scalar, Type type) {
        if (!completes) {
            return;
        }
        if (!Completion.completes(scalar)) {
            endWith(List.of(asStatement(scalar, scalar.span())));
            return;
        }
        scalars.add(scalar);
        types.add(type);
    }

    /// Returns whether every operand added can complete normally.
    boolean completes() {
        return completes;
    }

    /// Returns the scalars, in the order they were added.
    List<BoundExpression> scalars() {
        return List.copyOf(scalars);
    }

    /// Returns whether evaluating one of the scalars outside the range from `from`, inclusive, to `to`, exclusive,
    /// has an effect; with `from` equal to `to`, whether any of them has.
    boolean hasEffectOutside(int from, int to) {
        for (var index = 0; index < scalars.size(); index++) {
            var outside = index < from || index >= to;
            if (outside && !Purity.hasNoEffect(scalars.get(index))) {
                return true;
            }
        }
        return false;
    }

    /// Returns whether every scalar is a literal or a read of a local ([Purity#isLocalReadOrLiteral]).
    boolean allLocalReadsOrLiterals() {
        for (var scalar : scalars) {
            if (!Purity.isLocalReadOrLiteral(scalar)) {
                return false;
            }
        }
        return true;
    }

    /// Stores each scalar that is not pure in a hidden variable, in order, and puts a read of that variable in its
    /// place: the scalars are then pure, and can be evaluated in any order, or left out.
    void storeImpureScalars() {
        for (var index = 0; index < scalars.size(); index++) {
            var scalar = scalars.get(index);
            if (!Purity.isPure(scalar)) {
                var span = scalar.span();
                var hidden = new LocalVariable(HIDDEN_NAME, types.get(index), LocalKind.HIDDEN, span);
                prelude.add(new BoundStatement.VariableDeclaration(hidden, scalar, span));
                scalars.set(index, new BoundExpression.LocalRead(hidden, span));
            }
        }
    }

    /// Returns the expansion of what was added.
    Expansion toExpansion() {
        return completes ? new Expansion(prelude, scalars, true) : Expansion.never(prelude);
    }

    /// Ends the operands with `statements`, which cannot complete normally: the scalars gathered so far are
    /// evaluated before them, for their effects.
    private void endWith(List<BoundStatement> statements) {
        for (var scalar : scalars) {
            if (!Purity.hasNoEffect(scalar)) {
                prelude.add(new BoundStatement.ExpressionStatement(scalar, scalar.span()));
            }
        }
        scalars.clear();
        types.clear();
        prelude.addAll(statements);
        completes = false;
    }
}
