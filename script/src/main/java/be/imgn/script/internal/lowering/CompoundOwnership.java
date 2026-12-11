package be.imgn.script.internal.lowering;

import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.CollectionType;
import be.imgn.script.internal.semantics.LocalVariable;
import be.imgn.script.internal.semantics.LocalVariable.LocalKind;
import be.imgn.script.internal.semantics.ScalarPlace;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.syntax.SourceSpan;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// The ownership of the collection scalars of compound values: structs, variants, `Option`s and `Result`s that hold
/// collections (milestone 5 design 2.3, 2.6).
///
/// A compound value taken apart ([Expansion]) holds each of its collection scalars in one of three ways:
///
/// - **owned**: a read of a counted hidden local (an `OWNED` local) that a frame of [OwnershipFrames] releases when
///   it ends, unless a store moves it out first: a construction, a call's result, a block, `if` or `match` value,
///   an element read through its storage, or a field of one of these;
/// - **borrowed**: a read of a variable, or of a field of one, which counts nothing, protected by R3 where the
///   operation holding it decided so;
/// - **uncounted**: the immortal empty storage of a constant, or the `null` of a variant's unused slot.
///
/// Stores move owned scalars (the store, then the owner set to `null`) and retain borrowed ones (R1), and release
/// what they overwrite after storing (R2).
final class CompoundOwnership {

    private static final String OLD_NAME = "old";

    private static final String RETURNED_NAME = "returned";

    private final Layouts layouts;
    private final OwnershipFrames frames;
    private final ScalarExpansion expansion;
    private final Lowerer lowerer;

    CompoundOwnership(Layouts layouts, OwnershipFrames frames, ScalarExpansion expansion, Lowerer lowerer) {
        this.layouts = layouts;
        this.frames = frames;
        this.expansion = expansion;
        this.lowerer = lowerer;
    }

    /// Returns whether a value of `type` holds a collection scalar.
    boolean holdsCollection(Type type) {
        return layouts.holdsCollection(type);
    }

    /// Returns the positions of the collection scalars in the layout of `type`.
    List<Integer> collectionPositions(Type type) {
        var positions = new ArrayList<Integer>();
        var scalars = layouts.layoutOf(type).scalars();
        for (var position = 0; position < scalars.size(); position++) {
            if (scalars.get(position).type() instanceof CollectionType) {
                positions.add(position);
            }
        }
        return positions;
    }

    /// Returns the counted hidden local that `scalar` reads, if it is the read of an owned value; else `null`.
    static @Nullable LocalVariable ownerOf(BoundExpression scalar) {
        if (scalar instanceof BoundExpression.LocalRead read && read.variable().kind() == LocalKind.OWNED) {
            return read.variable();
        }
        return null;
    }

    /// Returns whether `scalar`, a collection scalar, needs no count: the empty storage, immortal, or `null`.
    private static boolean isUncounted(BoundExpression scalar) {
        return scalar instanceof BoundExpression.EmptyStorage || scalar instanceof BoundExpression.NullLiteral;
    }

    /// Returns `value`, of a type that holds collections, taken apart with each collection scalar owned or
    /// uncounted: a borrowed one retained at once (R1), where it was read.
    Expansion owned(BoundExpression value) {
        if (value.type() instanceof CollectionType) {
            var owned = lowerer.collections().owned(value);
            return owned.completes()
                    ? new Expansion(owned.prelude(), List.of(owned.read()), true)
                    : Expansion.never(owned.prelude());
        }
        return retainBorrowed(expansion.expand(value), value.type());
    }

    /// Returns `value`, a value of `type` taken apart, with each borrowed collection scalar retained into an owned
    /// local; the scalars that are not pure are first stored in hidden locals, in order, so that the retains do not
    /// move a read ahead of them.
    Expansion retainBorrowed(Expansion value, Type type) {
        if (!value.completes()) {
            return value;
        }
        var borrowed = new ArrayList<Integer>();
        for (var position : collectionPositions(type)) {
            var scalar = value.scalars().get(position);
            if (ownerOf(scalar) == null && !isUncounted(scalar)) {
                borrowed.add(position);
            }
        }
        if (borrowed.isEmpty()) {
            return value;
        }
        var operands = new ScalarOperands();
        operands.add(value, scalarTypesOf(type));
        operands.storeImpureScalars();
        var stored = operands.toExpansion();
        var prelude = new ArrayList<>(stored.prelude());
        var scalars = new ArrayList<>(stored.scalars());
        for (var position : borrowed) {
            var scalar = scalars.get(position);
            var owner = frames.ownedTemp(scalar.type(), scalar.span());
            prelude.add(new BoundStatement.Assignment(owner, RuntimeCalls.retain(scalar), scalar.span()));
            scalars.set(position, RuntimeCalls.read(owner, scalar.span()));
        }
        return new Expansion(prelude, scalars, true);
    }

    /// Returns `value`, the value of a call of type `type` whose scalars are reads of hidden locals, with each
    /// collection scalar moved into an owned local of the innermost frame: a call's result is owned (design 2.6,
    /// return registers).
    Expansion adoptResult(Expansion value, Type type) {
        if (!value.completes() || !holdsCollection(type)) {
            return value;
        }
        var prelude = new ArrayList<>(value.prelude());
        var scalars = new ArrayList<>(value.scalars());
        for (var position : collectionPositions(type)) {
            var scalar = scalars.get(position);
            var owner = frames.ownedTemp(scalar.type(), scalar.span());
            prelude.add(new BoundStatement.Assignment(owner, scalar, scalar.span()));
            scalars.set(position, RuntimeCalls.read(owner, scalar.span()));
        }
        return new Expansion(prelude, scalars, true);
    }

    /// Returns `reads`, the scalar reads of `operand`, a variable or a field of one, with each collection scalar
    /// protected or checked, if the operation holding `operand` decided so (R3, plan refinement 6).
    Expansion borrowed(BoundExpression operand, Expansion reads) {
        var protect = frames.takeProtection(operand);
        var check = frames.takeCheck(operand);
        if (!reads.completes() || !(protect || check)) {
            return reads;
        }
        var span = operand.span();
        var prelude = new ArrayList<>(reads.prelude());
        var scalars = new ArrayList<>(reads.scalars());
        for (var position : collectionPositions(operand.type())) {
            var held = frames.capture(scalars.get(position), protect, check, prelude, span);
            scalars.set(position, RuntimeCalls.read(held, span));
        }
        return new Expansion(prelude, scalars, true);
    }

    /// Returns the statements that store `value`, of type `type`, into `targets`, which hold no counted reference
    /// (a declaration, a result local): its collection scalars owned, then moved.
    List<BoundStatement> initialise(List<ScalarPlace> targets, BoundExpression value, SourceSpan span) {
        var owned = owned(value);
        var statements = new ArrayList<>(owned.prelude());
        if (owned.completes()) {
            statements.add(new BoundStatement.ScalarAssignment(targets, owned.scalars(), span));
            addClears(statements, owned, span);
        }
        return statements;
    }

    /// Returns the statements that store `value` into `targets`, the places of a value of a type holding
    /// collections (design 2.6, changes of places): the value owned, the old collection scalars read, those of a
    /// module variable checked replaceable (design 5.4 rule 3), the new value stored and moved, then the old ones
    /// released (R2). A local's need no check: E0285 rejects the replacement of a local a `for var` loop pins.
    List<BoundStatement> replace(List<ScalarPlace> targets, BoundExpression value, SourceSpan span) {
        var owned = owned(value);
        var statements = new ArrayList<>(owned.prelude());
        if (!owned.completes()) {
            return statements;
        }
        var olds = new ArrayList<BoundExpression>();
        for (var position : collectionPositions(value.type())) {
            var target = targets.get(position);
            // The target's own type types the old scalar: the new value's may be a `null` of no storage class.
            var targetRead = readOf(target, span);
            var old = CollectionLowering.hidden(OLD_NAME, targetRead.type(), statements, targetRead, span);
            olds.add(old);
            if (!(target instanceof ScalarPlace.LocalPlace)) {
                statements.add(RuntimeCalls.requireReplaceable(old));
            }
        }
        statements.add(new BoundStatement.ScalarAssignment(targets, owned.scalars(), span));
        addClears(statements, owned, span);
        for (var old : olds) {
            statements.add(RuntimeCalls.releaseValue(old));
        }
        return statements;
    }

    /// Returns `owned`, a value whose collection scalars are owned or uncounted, with each owned one moved into a
    /// hidden local that no exit releases: the value a `return` gives (design 5.4 rule 4).
    static Expansion movedOut(Expansion owned, SourceSpan span) {
        if (!owned.completes()) {
            return owned;
        }
        var prelude = new ArrayList<>(owned.prelude());
        var scalars = new ArrayList<>(owned.scalars());
        for (var position = 0; position < scalars.size(); position++) {
            var owner = ownerOf(scalars.get(position));
            if (owner != null) {
                scalars.set(
                        position,
                        CollectionLowering.hidden(
                                RETURNED_NAME, owner.type(), prelude, RuntimeCalls.read(owner, span), span));
                prelude.add(RuntimeCalls.clear(owner, span));
            }
        }
        return new Expansion(prelude, scalars, true);
    }

    /// Adds to `statements` the end of a move of each owned scalar of `owned`: its owner set to `null` (R1).
    static void addClears(List<BoundStatement> statements, Expansion owned, SourceSpan span) {
        for (var scalar : owned.scalars()) {
            var owner = ownerOf(scalar);
            if (owner != null) {
                statements.add(RuntimeCalls.clear(owner, span));
            }
        }
    }

    /// Returns the releases of the counted references `local` holds, a collection local or a compound local holding
    /// collections, at the end of its use on the line of `span` (R5).
    List<BoundStatement> releasesOf(LocalVariable local, SourceSpan span) {
        if (!Layouts.isCompound(local.type())) {
            return local.isCounted() ? frames.releaseOf(local, span) : List.of();
        }
        var statements = new ArrayList<BoundStatement>();
        for (var scalar : expansion.scalarsOf(local)) {
            if (scalar.isCounted()) {
                statements.addAll(frames.releaseOf(scalar, span));
            }
        }
        return statements;
    }

    /// Returns whether `variable` holds counted references: a counted collection local, or a compound local of a
    /// counted kind whose type holds collections.
    boolean holdsCountedReferences(LocalVariable variable) {
        if (variable.isCounted()) {
            return true;
        }
        var kind = variable.kind();
        var countedKind = kind == LocalKind.LET || kind == LocalKind.VAR || kind == LocalKind.OWNED;
        return countedKind && Layouts.isCompound(variable.type()) && holdsCollection(variable.type());
    }

    private static BoundExpression readOf(ScalarPlace place, SourceSpan span) {
        return switch (place) {
            case ScalarPlace.LocalPlace(var local) -> RuntimeCalls.read(local, span);
            case ScalarPlace.CellPlace(var variable) -> new BoundExpression.ModuleVariableRead(variable, span);
            case ScalarPlace.GlobalCellPlace _ ->
                throw new IllegalStateException("a global variable holding a collection: " + place);
        };
    }

    /// Returns the types of the scalars in the layout of `type`, in order: for a pool slot of storages, the
    /// type of the slot, whichever variant stores a collection there.
    List<Type> scalarTypesOf(Type type) {
        var types = new ArrayList<Type>();
        for (var scalar : layouts.layoutOf(type).scalars()) {
            types.add(scalar.type());
        }
        return types;
    }
}
