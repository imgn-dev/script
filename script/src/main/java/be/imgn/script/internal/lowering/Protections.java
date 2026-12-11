package be.imgn.script.internal.lowering;

import be.imgn.script.internal.semantics.BoundBlock;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.BoundTreeWalker;
import be.imgn.script.internal.semantics.CollectionForms;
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
/// - A read of any other place, a module variable or a `for var` alias, is protected when a later operand may have
///   an effect, or the operation runs script code.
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
        /// A module variable, a host array or a `for var` alias, which code the operation runs may change.
        SHARED
    }

    /// Returns where the value of `operand`, a bound expression of a type holding collections, comes from: a field
    /// of a variable, at any depth, comes from that variable.
    static Source sourceOf(BoundExpression operand) {
        return switch (rootOf(operand)) {
            case BoundExpression.LocalRead read -> sourceOfLocal(read.variable());
            case BoundExpression.ModuleVariableRead _,
                    BoundExpression.GlobalVariableRead _,
                    BoundExpression.HostArrayRead _ -> Source.SHARED;
            case BoundExpression.EmptyCollection _, BoundExpression.FunctionConstant _ -> Source.STABLE;
            default -> Source.OWNED;
        };
    }

    /// Returns where the value of a local comes from: a `for var` alias is an element of a collection that code the
    /// operation runs may change, as a module variable is.
    private static Source sourceOfLocal(LocalVariable variable) {
        return switch (variable.kind()) {
            case VAR -> Source.VAR_LOCAL;
            case ALIAS -> Source.SHARED;
            default -> Source.STABLE;
        };
    }

    /// Returns the expression `operand` reads a field of, at any depth, or `operand` itself if it is no field
    /// read. A block holding only a value is that value, which the lowering reads in place (design 2.6), so it
    /// is looked through, at any level.
    static BoundExpression rootOf(BoundExpression operand) {
        var root = withoutValueBlocks(operand);
        while (root instanceof BoundExpression.FieldRead read) {
            root = withoutValueBlocks(read.target());
        }
        return root;
    }

    /// Returns the value of `expression` if it is a block holding only a value, at any depth of such blocks, or
    /// `expression` itself.
    private static BoundExpression withoutValueBlocks(BoundExpression expression) {
        var inner = expression;
        while (inner instanceof BoundExpression.BlockValue block
                && block.block().statements().isEmpty()) {
            var value = block.block().value();
            if (value == null) {
                return inner;
            }
            inner = value;
        }
        return inner;
    }

    /// Returns whether `expression` is a read of a local, a module variable, a global variable or a host array.
    static boolean isVariableRead(BoundExpression expression) {
        return expression instanceof BoundExpression.LocalRead
                || expression instanceof BoundExpression.ModuleVariableRead
                || expression instanceof BoundExpression.GlobalVariableRead
                || expression instanceof BoundExpression.HostArrayRead;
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

    /// Returns whether one of `expressions` may have an effect on a place that is not one of its function's locals,
    /// by the test [#bodyHasEffect(BoundBlock)] applies to a loop body: arithmetic, conversions, constructions and
    /// reads of any kind change nothing that a module variable, a global variable or an alias reaches, while every
    /// call does, as far as this test knows.
    static boolean anyHasEffect(List<BoundExpression> expressions) {
        var finder = new EffectFinder();
        for (var expression : expressions) {
            finder.walker.walk(expression);
        }
        return finder.found;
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
    /// at it, at any depth, a `for var` loop over one included.
    static boolean bodyChanges(BoundBlock body, LocalVariable variable) {
        var finder = new ChangeFinder(variable);
        finder.walker.walk(new BoundStatement.BlockStatement(body));
        return finder.found;
    }

    /// Returns whether `body`, the body of a loop, may have an effect on a place that is not one of its function's
    /// locals (milestone 4 design 7.5 rule 1): a call of any kind, which may run script code, a changing method, an
    /// interpolation or an equality that may call script code, a collection's text form whose elements have a
    /// script `toString`, a collection member that takes a function, which may run script code (milestone 6 design
    /// 4.2), or a store into a module, global or Java variable or field, or into a field or an element of one. A
    /// write through a `for var` alias, which changes an element of a collection, and a `for var` loop over a
    /// place that is not a local, count too.
    static boolean bodyHasEffect(BoundBlock body) {
        var finder = new EffectFinder();
        finder.walker.walk(new BoundStatement.BlockStatement(body));
        return finder.found;
    }

    /// Returns the local at the root of `place`, if it is one.
    static @Nullable LocalVariable rootLocal(FieldPlace.PlaceRoot root) {
        return root instanceof FieldPlace.PlaceRoot.LocalRoot(var local) ? local : null;
    }

    /// Returns whether a change of a place rooted at `root` may change what is not one of its function's locals: a
    /// place rooted at a module or global variable, or at a `for var` alias.
    static boolean changesShared(FieldPlace.PlaceRoot root) {
        var local = rootLocal(root);
        return local == null || local.kind() == LocalKind.ALIAS;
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
                case BoundStatement.CollectionFor loop -> {
                    var place = loop.place();
                    found |= place != null && changes(place);
                }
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
                case BoundStatement.FieldStore store ->
                    changesShared(store.place().root());
                case BoundStatement.ElementStore store ->
                    changesShared(store.place().root());
                case BoundStatement.CollectionFor loop -> {
                    var place = loop.place();
                    yield place != null && changesShared(place.root());
                }
                default -> false;
            };
        }

        private void visit(BoundExpression expression) {
            found |= switch (expression) {
                case BoundExpression.Invocation _,
                        BoundExpression.Interpolation _,
                        BoundExpression.CompoundEquality _ -> true;
                case BoundExpression.CollectionChange change ->
                    changesShared(change.place().root()) || change.member().takesFunction();
                case BoundExpression.CollectionCall call -> call.member().takesFunction();
                case BoundExpression.CollectionText text -> CollectionForms.textRunsScriptCode(text.collectionType());
                default -> false;
            };
        }
    }
}
