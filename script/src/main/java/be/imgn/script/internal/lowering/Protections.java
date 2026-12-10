package be.imgn.script.internal.lowering;

import be.imgn.script.internal.semantics.BoundBlock;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.BoundTreeWalker;
import be.imgn.script.internal.semantics.ElementPlace;
import be.imgn.script.internal.semantics.FieldPlace;
import be.imgn.script.internal.semantics.LocalVariable;
import be.imgn.script.internal.semantics.LocalVariable.LocalKind;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// R3's decisions (milestone 5 design 2.3): which borrowed collection operand of an operation is protected from its
/// read to the end of the operation, decided on the bound operands, before they are lowered.
///
/// - A read of a `let` local, a parameter or a hidden local, or an empty literal, is never protected: nothing
///   changes it while it is in scope.
/// - A read of a `var` local is protected when a later operand changes that local: an assignment, or a change of a
///   place rooted at it, at any depth. No callee reaches the caller's locals.
/// - A read of any other place, a module variable, is protected when a later operand may have an effect, or the
///   operation runs script code.
/// - Any other operand gives an owned value, which needs no protection.
final class Protections {

    private Protections() {}

    /// Where a collection operand's value comes from.
    enum Source {
        /// A new value, held by a counted hidden local (R1, R4).
        OWNED,
        /// A local that nothing changes while it is in scope, or the empty storage.
        STABLE,
        /// A `var` local.
        VAR_LOCAL,
        /// A module variable, which code the operation runs may change.
        SHARED
    }

    /// Returns where the value of `operand`, a bound expression of a type holding collections, comes from: a field
    /// of a variable, at any depth, comes from that variable.
    static Source sourceOf(BoundExpression operand) {
        return switch (rootOf(operand)) {
            case BoundExpression.LocalRead read ->
                read.variable().kind() == LocalKind.VAR ? Source.VAR_LOCAL : Source.STABLE;
            case BoundExpression.ModuleVariableRead _, BoundExpression.GlobalVariableRead _ -> Source.SHARED;
            case BoundExpression.EmptyCollection _ -> Source.STABLE;
            default -> Source.OWNED;
        };
    }

    /// Returns the expression `operand` reads a field of, at any depth, or `operand` itself if it is no field read.
    static BoundExpression rootOf(BoundExpression operand) {
        var root = operand;
        while (root instanceof BoundExpression.FieldRead read) {
            root = read.target();
        }
        return root;
    }

    /// Returns whether `expression` is a read of a local, a module variable or a global variable.
    static boolean isVariableRead(BoundExpression expression) {
        return expression instanceof BoundExpression.LocalRead
                || expression instanceof BoundExpression.ModuleVariableRead
                || expression instanceof BoundExpression.GlobalVariableRead;
    }

    /// Returns whether the value of `operand`, a bound collection expression, is borrowed.
    static boolean isBorrowed(BoundExpression operand) {
        return sourceOf(operand) != Source.OWNED;
    }

    /// Returns whether operand `index` of `operands`, bound, in evaluation order, is protected at its read.
    static boolean needsProtection(List<BoundExpression> operands, int index, boolean runsScriptCode) {
        var later = operands.subList(index + 1, operands.size());
        return switch (sourceOf(operands.get(index))) {
            case OWNED, STABLE -> false;
            case VAR_LOCAL -> anyChanges(later, ((BoundExpression.LocalRead) rootOf(operands.get(index))).variable());
            case SHARED -> runsScriptCode || anyHasEffect(later);
        };
    }

    /// Returns whether one of `expressions` may have an effect: anything but a literal or a read of a local.
    static boolean anyHasEffect(List<BoundExpression> expressions) {
        for (var expression : expressions) {
            if (!(expression instanceof BoundExpression.Literal)
                    && !(expression instanceof BoundExpression.LocalRead)
                    && !(expression instanceof BoundExpression.EmptyCollection)) {
                return true;
            }
        }
        return false;
    }

    /// Returns whether one of `expressions` changes the local `variable`: assigns it, or changes a place rooted at it.
    static boolean anyChanges(List<BoundExpression> expressions, LocalVariable variable) {
        var finder = new ChangeFinder(variable);
        for (var expression : expressions) {
            finder.walker.walk(expression);
        }
        return finder.found;
    }

    /// Returns whether `body`, the body of a loop, changes the local `variable`: assigns it, or changes a place rooted
    /// at it, at any depth.
    static boolean bodyChanges(BoundBlock body, LocalVariable variable) {
        var finder = new ChangeFinder(variable);
        finder.walker.walk(new BoundStatement.BlockStatement(body));
        return finder.found;
    }

    /// Returns whether `body`, the body of a loop, may have an effect on a place that is not one of its function's
    /// locals (milestone 4 design 7.5 rule 1): a call of any kind, which may run script code, a changing method, an
    /// interpolation or an equality that may call script code, or a store into a module, global or Java variable or
    /// field, or into a field or an element of one.
    static boolean bodyHasEffect(BoundBlock body) {
        var finder = new EffectFinder();
        finder.walker.walk(new BoundStatement.BlockStatement(body));
        return finder.found;
    }

    /// Returns the local at the root of `place`, if it is one.
    static @Nullable LocalVariable rootLocal(FieldPlace.PlaceRoot root) {
        return root instanceof FieldPlace.PlaceRoot.LocalRoot(var local) ? local : null;
    }

    /// Walks a bound tree and records whether it changes one local.
    private static final class ChangeFinder {

        private final LocalVariable variable;
        private final BoundTreeWalker walker;
        private boolean found;

        ChangeFinder(LocalVariable variable) {
            this.variable = variable;
            this.walker = new BoundTreeWalker(this::visit, this::visit);
        }

        private void visit(BoundStatement statement) {
            switch (statement) {
                case BoundStatement.Assignment assignment -> found |= assignment.variable() == variable;
                case BoundStatement.CompoundAssignment assignment -> found |= assignment.variable() == variable;
                case BoundStatement.ElementStore store -> found |= changes(store.place());
                case BoundStatement.FieldStore store ->
                    found |= rootLocal(store.place().root()) == variable;
                default -> {
                    // Changes no local.
                }
            }
        }

        private void visit(BoundExpression expression) {
            if (expression instanceof BoundExpression.CollectionChange change) {
                found |= changes(change.place());
            }
        }

        private boolean changes(ElementPlace place) {
            return rootLocal(place.root()) == variable;
        }
    }

    /// Walks a bound tree and records whether it may have an effect outside its function's locals.
    private static final class EffectFinder {

        private final BoundTreeWalker walker = new BoundTreeWalker(this::visit, this::visit);
        private boolean found;

        private void visit(BoundStatement statement) {
            found |= switch (statement) {
                case BoundStatement.ModuleVariableStore _,
                        BoundStatement.GlobalVariableStore _,
                        BoundStatement.JavaFieldStore _ -> true;
                case BoundStatement.FieldStore store -> rootLocal(store.place().root()) == null;
                case BoundStatement.ElementStore store ->
                    rootLocal(store.place().root()) == null;
                default -> false;
            };
        }

        private void visit(BoundExpression expression) {
            found |= switch (expression) {
                case BoundExpression.Invocation _,
                        BoundExpression.Interpolation _,
                        BoundExpression.CompoundEquality _ -> true;
                case BoundExpression.CollectionChange change ->
                    rootLocal(change.place().root()) == null;
                default -> false;
            };
        }
    }
}
