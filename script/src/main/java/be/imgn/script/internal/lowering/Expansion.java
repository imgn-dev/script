package be.imgn.script.internal.lowering;

import be.imgn.script.internal.semantics.BoundBlock;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.syntax.SourceSpan;
import java.util.ArrayList;
import java.util.List;

/// A value taken apart into its scalars by [ScalarExpansion] (milestone 4 design 7.5): statements to run first, then
/// one lowered scalar expression per scalar of the value's layout, evaluated in layout order right after them.
///
/// @param prelude the statements that run first: hidden variables that hold operands, in evaluation order
/// @param scalars the scalars, in layout order; empty when the value cannot complete normally
/// @param completes whether evaluating the value can complete normally; when it cannot, the prelude ends with the
///     statement that cannot, and nothing follows it
record Expansion(List<BoundStatement> prelude, List<BoundExpression> scalars, boolean completes) {

    Expansion {
        prelude = List.copyOf(prelude);
        scalars = List.copyOf(scalars);
    }

    /// Returns the expansion of a value made of `scalars`, with nothing to run first.
    static Expansion of(List<BoundExpression> scalars) {
        return new Expansion(List.of(), scalars, true);
    }

    /// Returns the expansion of a value whose evaluation runs `prelude`, which cannot complete normally.
    static Expansion never(List<BoundStatement> prelude) {
        return new Expansion(prelude, List.of(), false);
    }

    /// Returns this value evaluated after `statements`, which complete normally.
    Expansion after(List<BoundStatement> statements) {
        var all = new ArrayList<>(statements);
        all.addAll(prelude);
        return new Expansion(all, scalars, completes);
    }

    /// Returns the expansion of the scalars from `from`, inclusive, to `to`, exclusive: a part of this value, such as
    /// one of its fields. The scalars left out must have no effect.
    Expansion slice(int from, int to) {
        return new Expansion(prelude, scalars.subList(from, to), true);
    }

    /// Returns `value`, an expression of the scalars of this expansion, evaluated after the prelude: in a value block
    /// when there is a prelude, so that the block stands where the expression was (rule 1).
    BoundExpression around(BoundExpression value, SourceSpan span) {
        if (prelude.isEmpty()) {
            return value;
        }
        return new BoundExpression.BlockValue(new BoundBlock(prelude, value, true, span), value.type());
    }

    /// Returns the value of this expansion of one scalar, of type `type`: the scalar after the prelude, or, when the
    /// value cannot complete normally, a block of type `type` that runs the prelude and never completes.
    BoundExpression scalarValue(Type type, SourceSpan span) {
        return completes ? around(scalars.getFirst(), span) : neverValue(type, span);
    }

    /// Returns a block of type `type` that runs the prelude, which cannot complete normally.
    BoundExpression neverValue(Type type, SourceSpan span) {
        return new BoundExpression.BlockValue(new BoundBlock(prelude, null, false, span), type);
    }

    /// Returns the statements that evaluate this value and discard it: the prelude, then the scalars that have an
    /// effect.
    List<BoundStatement> discarded() {
        var statements = new ArrayList<>(prelude);
        for (var scalar : scalars) {
            if (!Purity.hasNoEffect(scalar)) {
                statements.add(new BoundStatement.ExpressionStatement(scalar, scalar.span()));
            }
        }
        return statements;
    }
}
