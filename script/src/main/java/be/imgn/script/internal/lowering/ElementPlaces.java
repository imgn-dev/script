package be.imgn.script.internal.lowering;

import static be.imgn.script.internal.lowering.Completion.asStatement;
import static be.imgn.script.internal.lowering.Completion.completes;

import be.imgn.script.internal.layout.ColumnLayout;
import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.runtime.CompilerRuntime;
import be.imgn.script.internal.semantics.BoundBinaryOperator;
import be.imgn.script.internal.semantics.BoundBlock;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundIfArm;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.BoundTreeWalker;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.CollectionMember;
import be.imgn.script.internal.semantics.CollectionType;
import be.imgn.script.internal.semantics.ElementPlace;
import be.imgn.script.internal.semantics.ElementPlace.PlaceStep;
import be.imgn.script.internal.semantics.FieldPlace;
import be.imgn.script.internal.semantics.LocalVariable;
import be.imgn.script.internal.semantics.LocalVariable.LocalKind;
import be.imgn.script.internal.semantics.OptionType;
import be.imgn.script.internal.semantics.ScalarPlace;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.syntax.SourceSpan;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// The changes of places reached through elements (milestone 5 design 1.4, 2.4, 2.6): `c[i] = v`, `c[i] op= v`,
/// `c[i].f = v`, `list.add(v)` and `list.removeLast()`, each lowered in 1.4's order:
///
/// 1. the indices along the place's path, left to right, each once, into hidden locals;
/// 2. for `op=`, the current value of the place, its indices checked, which [BoundExpression.PlaceValue] reads;
/// 3. the value and the arguments, a collection among them owned (retained if borrowed, R1);
/// 4. the place **resolved** from its root: each collection on the path read from its holder and, when shared,
///    detached, the copy stored in the holder before the original is released (R8), then indexed, its index checked
///    again;
/// 5. the store (a collection element's old value released after, R2), or the method's change.
final class ElementPlaces {

    private static final String PATH_NAME = "path";

    private static final String COPY_NAME = "copy";

    private static final String CURRENT_NAME = "current";

    private static final String VALUE_NAME = "value";

    private static final String OLD_NAME = "old";

    private static final String LENGTH_NAME = "length";

    private final Lowerer lowerer;
    private final ScalarExpansion expansion;
    private final OwnershipFrames frames;
    private final CollectionLowering collections;
    private final Layouts layouts;

    /// The current value of each place whose compound assignment is being lowered, innermost first.
    private final Deque<List<BoundExpression>> currentValues = new ArrayDeque<>();

    ElementPlaces(Lowerer lowerer, ScalarExpansion expansion, OwnershipFrames frames, CollectionLowering collections) {
        this.lowerer = lowerer;
        this.expansion = expansion;
        this.frames = frames;
        this.collections = collections;
        this.layouts = expansion.layouts();
    }

    /// Returns the scalars of the current value of the place being assigned, which `value` stands for.
    List<BoundExpression> currentValue(BoundExpression.PlaceValue value) {
        var current = currentValues.peek();
        if (current == null) {
            throw new IllegalStateException("the current value of no place: " + value);
        }
        return current;
    }

    /// Returns the statements of `place = value;` or `place op= value;` (whose value reads the place's current value).
    List<BoundStatement> store(BoundStatement.ElementStore store) {
        var place = store.place();
        var statements = new ArrayList<BoundStatement>();
        var indices = indices(place, statements);
        if (indices == null) {
            return statements;
        }
        var readsCurrent = readsCurrentValue(store.value());
        if (readsCurrent) {
            currentValues.push(readPlace(place, indices, statements, store.span()));
        }
        var value = evaluate(store.value(), statements);
        if (readsCurrent) {
            currentValues.pop();
        }
        if (value == null) {
            return statements;
        }
        var holder = resolve(place, indices, place.steps().size(), statements, store.span());
        write(holder, place.type(), value, statements, store.span());
        var storage = holder.storage();
        if (storage != null) {
            addIfPresent(statements, frames.changed(storage));
        }
        return statements;
    }

    /// Returns `place.add(value)`, a value of type `()`: the element evaluated, the collection resolved, a slot
    /// reserved (growing it if full), the element's columns written there, then published (design 4.3).
    BoundExpression add(BoundExpression.CollectionChange change) {
        requireMember(change, CollectionMember.ADD);
        var span = change.span();
        var place = change.place();
        var statements = new ArrayList<BoundStatement>();
        var indices = indices(place, statements);
        var value = indices == null ? null : evaluate(change.arguments().getFirst(), statements);
        if (indices == null || value == null) {
            return new BoundExpression.BlockValue(new BoundBlock(statements, null, false, span), BuiltinType.UNIT);
        }
        var storage = resolveCollection(place, indices, statements, span);
        var type = (CollectionType) place.type();
        statements.add(RuntimeCalls.statement(
                RuntimeCalls.call(CompilerRuntime.COLUMN_STORAGE_RESERVE_SLOT, BuiltinType.UNIT, span, storage)));
        var slot = CollectionLowering.hidden(
                LENGTH_NAME, BuiltinType.I32, statements, CollectionLowering.lengthOf(storage, span), span);
        var holder = new Holder.Element(storage, slot, collections.columnsOf(type.elementType()));
        writeFresh(holder, value, statements, span);
        statements.add(RuntimeCalls.statement(
                RuntimeCalls.call(CompilerRuntime.COLUMN_STORAGE_APPEND_SLOT, BuiltinType.UNIT, span, storage)));
        addIfPresent(statements, frames.changed(storage));
        return new BoundExpression.BlockValue(new BoundBlock(statements, null, true, span), BuiltinType.UNIT);
    }

    /// Returns `place.removeLast()` taken apart: `None` when the resolved collection is empty, otherwise `Some` of
    /// its last element, read before the element is removed. The element's collections, read into hidden locals
    /// that count nothing, move to owned locals only once the removal returned, as the storage no longer holds them
    /// (plan refinement 13).
    Expansion removeLast(BoundExpression.CollectionChange change) {
        requireMember(change, CollectionMember.REMOVE_LAST);
        var span = change.span();
        var place = change.place();
        var statements = new ArrayList<BoundStatement>();
        var indices = indices(place, statements);
        if (indices == null) {
            return Expansion.never(statements);
        }
        var storage = resolveCollection(place, indices, statements, span);
        var length = CollectionLowering.hidden(
                LENGTH_NAME, BuiltinType.I32, statements, CollectionLowering.lengthOf(storage, span), span);
        var option = (OptionType) change.type();
        var results = collections.optionResults(option, statements, span);
        var last = new BoundExpression.Binary(
                BoundBinaryOperator.I32_SUBTRACT, length, RuntimeCalls.integer(1, span), BuiltinType.I32, span, span);
        var removal = new ArrayList<BoundStatement>();
        var index = CollectionLowering.hidden(LENGTH_NAME, BuiltinType.I32, removal, last, span);
        var noOwners = Collections.<@Nullable LocalVariable>nCopies(results.size(), null);
        removal.addAll(collections.someOf(option, results, noOwners, storage, index, span));
        removal.add(RuntimeCalls.statement(
                RuntimeCalls.call(CompilerRuntime.COLUMN_STORAGE_REMOVE_LAST, BuiltinType.UNIT, span, storage)));
        addIfPresent(removal, frames.changed(storage));
        var notEmpty = new BoundExpression.Binary(
                BoundBinaryOperator.I32_GREATER, length, RuntimeCalls.integer(0, span), BuiltinType.BOOL, span, span);
        statements.add(new BoundStatement.If(
                List.of(new BoundIfArm(notEmpty, new BoundBlock(removal, null, true, span))), null, true, span));
        var value = Expansion.of(CollectionLowering.readsOf(results, span));
        return lowerer.ownership().adoptResult(value.after(statements), option);
    }

    private static void requireMember(BoundExpression.CollectionChange change, CollectionMember member) {
        if (change.member() != member) {
            throw new IllegalStateException("not '" + member.memberName() + "': " + change.member());
        }
    }

    /// Evaluates the indices of `place`'s path into `statements`, each once (step 1), and returns them, or `null` when
    /// one cannot complete normally.
    @Nullable
    List<BoundExpression> indices(ElementPlace place, List<BoundStatement> statements) {
        var indices = new ArrayList<BoundExpression>();
        for (var step : place.steps()) {
            if (step instanceof PlaceStep.ElementStep element) {
                var index = collections.indexOperand(element.index(), statements, false);
                if (index == null) {
                    return null;
                }
                indices.add(index);
            }
        }
        return indices;
    }

    /// Evaluates `value` into `statements` (step 3), and returns its scalars, each a literal or a read of a local,
    /// a collection owned; or `null` when it cannot complete normally.
    private @Nullable Evaluated evaluate(BoundExpression value, List<BoundStatement> statements) {
        var span = value.span();
        if (lowerer.ownership().holdsCollection(value.type())) {
            return evaluateOwned(value, statements);
        }
        if (Layouts.isCompound(value.type())) {
            return evaluateCompound(value, statements);
        }
        var lowered = lowerer.lowerExpression(value);
        if (!completes(lowered)) {
            statements.add(asStatement(lowered, span));
            return null;
        }
        return new Evaluated(List.of(pure(lowered, statements)));
    }

    /// Evaluates `value`, of a type holding collections, into `statements`, and returns its scalars, each a literal
    /// or a read of a local, its collections owned (R1); or `null` when it cannot complete normally.
    private @Nullable Evaluated evaluateOwned(BoundExpression value, List<BoundStatement> statements) {
        var owned = lowerer.ownership().owned(value);
        statements.addAll(owned.prelude());
        if (!owned.completes()) {
            return null;
        }
        var reads = new ArrayList<BoundExpression>();
        for (var scalar : owned.scalars()) {
            reads.add(pure(scalar, statements));
        }
        return new Evaluated(reads);
    }

    /// Evaluates `value`, a compound value, into `statements`, and returns its scalars, each a literal or a read of a
    /// local; or `null` when it cannot complete normally.
    private @Nullable Evaluated evaluateCompound(BoundExpression value, List<BoundStatement> statements) {
        var scalars = expansion.expand(value);
        statements.addAll(scalars.prelude());
        if (!scalars.completes()) {
            return null;
        }
        var reads = new ArrayList<BoundExpression>();
        for (var scalar : scalars.scalars()) {
            reads.add(pure(scalar, statements));
        }
        return new Evaluated(reads);
    }

    private static BoundExpression pure(BoundExpression scalar, List<BoundStatement> statements) {
        if (Purity.isPure(scalar)) {
            return scalar;
        }
        return CollectionLowering.hidden(VALUE_NAME, scalar.type(), statements, scalar, scalar.span());
    }

    /// Reads the current value of `place` into hidden locals declared in `statements` (step 2), following its path
    /// without resolving it, each index checked, and returns their reads.
    private List<BoundExpression> readPlace(
            ElementPlace place, List<BoundExpression> indices, List<BoundStatement> statements, SourceSpan span) {
        var holder = follow(place, indices, statements, span);
        var current = new ArrayList<BoundExpression>();
        var scalars = layouts.layoutOf(place.type()).scalars();
        for (var position = 0; position < scalars.size(); position++) {
            var scalarType = scalars.get(position).type();
            var read = holder.read(holder.offset() + position, scalarType, span);
            current.add(CollectionLowering.hidden(CURRENT_NAME, scalarType, statements, read, span));
        }
        return current;
    }

    /// Reads the collection `place` is into a hidden local declared in `statements`, following its path without
    /// resolving it, each index checked, and returns its read: the entry of a `for var` loop, which ends there when
    /// the collection is empty (design 5.2).
    BoundExpression readCollection(
            ElementPlace place, List<BoundExpression> indices, List<BoundStatement> statements, SourceSpan span) {
        var holder = follow(place, indices, statements, span);
        var type = (CollectionType) place.type();
        return CollectionLowering.hidden(PATH_NAME, type, statements, holder.read(holder.offset(), type, span), span);
    }

    /// Follows the path of `place` into `statements` without resolving it, each index checked, and returns the
    /// holder of the place it reaches, with the offset of its first scalar.
    private Holder follow(
            ElementPlace place, List<BoundExpression> indices, List<BoundStatement> statements, SourceSpan span) {
        Holder holder = Holder.Root.of(this, place.root(), span);
        var type = rootTypeOf(place.root());
        var offset = 0;
        var nextIndex = 0;
        for (var step : place.steps()) {
            switch (step) {
                case PlaceStep.FieldStep(var field) -> {
                    offset += expansion.fieldOffset(type, field);
                    type = field.type();
                }
                case PlaceStep.ElementStep(var collection, var _) -> {
                    var storage = CollectionLowering.hidden(
                            PATH_NAME, collection, statements, holder.read(offset, collection, span), span);
                    var index = collections.checkedIndex(storage, indices.get(nextIndex++), statements, span);
                    holder = new Holder.Element(storage, index, collections.columnsOf(collection.elementType()));
                    type = collection.elementType();
                    offset = 0;
                }
            }
        }
        return holder.at(offset);
    }

    /// Resolves the place of a `for var` loop, a collection, into `statements` (design 2.4), and returns the
    /// storages on its path, root first, each made unique: those the loop pins, the last the one it iterates.
    List<BoundExpression> resolvePath(
            ElementPlace place, List<BoundExpression> indices, List<BoundStatement> statements, SourceSpan span) {
        var resolved = new ArrayList<BoundExpression>();
        var holder = resolve(place, indices, place.steps().size(), statements, span, resolved);
        resolved.add(unique(holder, holder.offset(), (CollectionType) place.type(), statements, span));
        return resolved;
    }

    /// Resolves the first `stepCount` steps of `place`'s path (step 4) into `statements`, and returns the holder of
    /// the place they reach, with the offset of its first scalar.
    private Holder resolve(
            ElementPlace place,
            List<BoundExpression> indices,
            int stepCount,
            List<BoundStatement> statements,
            SourceSpan span) {
        return resolve(place, indices, stepCount, statements, span, new ArrayList<>());
    }

    /// Resolves as [#resolve(ElementPlace, List, int, List, SourceSpan)] does, adding to `resolved` each storage on
    /// the path, made unique, root first.
    private Holder resolve(
            ElementPlace place,
            List<BoundExpression> indices,
            int stepCount,
            List<BoundStatement> statements,
            SourceSpan span,
            List<BoundExpression> resolved) {
        Holder holder = Holder.Root.of(this, place.root(), span);
        var type = rootTypeOf(place.root());
        var offset = 0;
        var nextIndex = 0;
        for (var step : place.steps().subList(0, stepCount)) {
            switch (step) {
                case PlaceStep.FieldStep(var field) -> {
                    offset += expansion.fieldOffset(type, field);
                    type = field.type();
                }
                case PlaceStep.ElementStep(var collection, var _) -> {
                    var storage = unique(holder, offset, collection, statements, span);
                    resolved.add(storage);
                    var index = collections.checkedIndex(storage, indices.get(nextIndex++), statements, span);
                    holder = new Holder.Element(storage, index, collections.columnsOf(collection.elementType()));
                    type = collection.elementType();
                    offset = 0;
                }
            }
        }
        return holder.at(offset);
    }

    /// Resolves the whole path of `place`, a collection a method changes, and returns its storage, made unique.
    private BoundExpression resolveCollection(
            ElementPlace place, List<BoundExpression> indices, List<BoundStatement> statements, SourceSpan span) {
        var holder = resolve(place, indices, place.steps().size(), statements, span);
        return unique(holder, holder.offset(), (CollectionType) place.type(), statements, span);
    }

    /// Reads the collection at `offset` of `holder` into a hidden local, and detaches it when it is shared: the copy
    /// is stored in the holder, then the original released (design 2.4, R8). Returns the read of that local.
    private BoundExpression unique(
            Holder holder, int offset, CollectionType type, List<BoundStatement> statements, SourceSpan span) {
        var storage = CollectionLowering.hidden(PATH_NAME, type, statements, holder.read(offset, type, span), span);
        var copy = new LocalVariable(COPY_NAME, type, LocalKind.HIDDEN, span);
        var copyRead = RuntimeCalls.read(copy, span);
        var detach = new ArrayList<BoundStatement>();
        detach.add(new BoundStatement.VariableDeclaration(
                copy, RuntimeCalls.call(CompilerRuntime.COLUMN_STORAGE_DETACH, type, span, storage), span));
        detach.add(holder.write(offset, copyRead, span));
        detach.add(RuntimeCalls.releaseValue(storage));
        detach.add(new BoundStatement.Assignment(((BoundExpression.LocalRead) storage).variable(), copyRead, span));
        var shared = RuntimeCalls.call(CompilerRuntime.COLUMN_STORAGE_IS_SHARED, BuiltinType.BOOL, span, storage);
        statements.add(new BoundStatement.If(
                List.of(new BoundIfArm(shared, new BoundBlock(detach, null, true, span))), null, true, span));
        return storage;
    }

    /// Writes `value`, of type `type`, at the place `holder` reaches (step 5): the collections it holds replace
    /// those held there, each checked replaceable before the first store (design 5.4 rule 3), and released after
    /// the store (R2).
    private void write(Holder holder, Type type, Evaluated value, List<BoundStatement> statements, SourceSpan span) {
        var olds = new ArrayList<BoundExpression>();
        for (var position : lowerer.ownership().collectionPositions(type)) {
            var oldType = value.scalars().get(position).type();
            var old = holder.read(holder.offset() + position, oldType, span);
            olds.add(CollectionLowering.hidden(OLD_NAME, oldType, statements, old, span));
        }
        for (var old : olds) {
            statements.add(RuntimeCalls.requireReplaceable(old));
        }
        writeScalars(holder, value, statements, span);
        clearOwners(value, statements, span);
        for (var old : olds) {
            statements.add(RuntimeCalls.releaseValue(old));
        }
    }

    /// Writes `value` at a fresh entry that `holder` reaches, which holds no collection.
    private static void writeFresh(Holder holder, Evaluated value, List<BoundStatement> statements, SourceSpan span) {
        writeScalars(holder, value, statements, span);
        clearOwners(value, statements, span);
    }

    private static void writeScalars(Holder holder, Evaluated value, List<BoundStatement> statements, SourceSpan span) {
        for (var position = 0; position < value.scalars().size(); position++) {
            statements.add(
                    holder.write(holder.offset() + position, value.scalars().get(position), span));
        }
    }

    private static void clearOwners(Evaluated value, List<BoundStatement> statements, SourceSpan span) {
        CompoundOwnership.addClears(statements, Expansion.of(value.scalars()), span);
    }

    private Type rootTypeOf(FieldPlace.PlaceRoot root) {
        return ScalarExpansion.rootTypeOf(root);
    }

    private static boolean readsCurrentValue(BoundExpression value) {
        var finder = new PlaceValueFinder();
        finder.walker.walk(value);
        return finder.found;
    }

    private static void addIfPresent(List<BoundStatement> statements, @Nullable BoundStatement statement) {
        if (statement != null) {
            statements.add(statement);
        }
    }

    /// Finds a [BoundExpression.PlaceValue] in a bound value.
    private static final class PlaceValueFinder {

        private final BoundTreeWalker walker = new BoundTreeWalker(PlaceValueFinder::ignore, this::visit);
        private boolean found;

        private void visit(BoundExpression expression) {
            found |= expression instanceof BoundExpression.PlaceValue;
        }

        private static void ignore(BoundStatement statement) {
            // Statements are walked into; none is a place's current value.
        }
    }

    /// The scalars of an evaluated value, each a literal or a read of a local; those of its collections that it
    /// owns read the counted locals they are moved out of.
    private record Evaluated(List<BoundExpression> scalars) {}

    /// What holds the scalars of a place: the root variable's locals or cells, or an element of a storage; `offset`
    /// is the position of the place's first scalar among them.
    private sealed interface Holder {

        int offset();

        Holder at(int offset);

        /// Returns the read of the scalar at `position`, of type `type`.
        BoundExpression read(int position, Type type, SourceSpan span);

        /// Returns the store of `value` into the scalar at `position`.
        BoundStatement write(int position, BoundExpression value, SourceSpan span);

        /// Returns the storage written in place, or `null` for a root variable.
        @Nullable
        BoundExpression storage();

        /// The scalars of the root variable of a path.
        record Root(List<ScalarPlace> places, List<BoundExpression> reads, int offset) implements Holder {

            /// Returns the holder of the scalars of `root`: its locals or cells, or, for a `for var` alias, the
            /// element it is, at its loop's counter.
            static Holder of(ElementPlaces owner, FieldPlace.PlaceRoot root, SourceSpan span) {
                if (root instanceof FieldPlace.PlaceRoot.LocalRoot(var local)) {
                    var alias = owner.collections.aliases().of(local);
                    if (alias != null) {
                        var storage = RuntimeCalls.read(alias.storage(), span);
                        return new Element(storage, RuntimeCalls.read(alias.index(), span), alias.columns());
                    }
                }
                return new Root(owner.expansion.placesOfRoot(root), owner.expansion.readsOfRoot(root, span), 0);
            }

            @Override
            public Holder at(int offset) {
                return new Root(places, reads, offset);
            }

            @Override
            public BoundExpression read(int position, Type type, SourceSpan span) {
                return reads.get(position);
            }

            @Override
            public BoundStatement write(int position, BoundExpression value, SourceSpan span) {
                return new BoundStatement.ScalarAssignment(List.of(places.get(position)), List.of(value), span);
            }

            @Override
            public @Nullable BoundExpression storage() {
                return null;
            }
        }

        /// The columns of an element of a storage, at a checked index.
        record Element(BoundExpression storage, BoundExpression index, ColumnLayout columns, int offset)
                implements Holder {

            Element(BoundExpression storage, BoundExpression index, ColumnLayout columns) {
                this(storage, index, columns, 0);
            }

            @Override
            public Holder at(int offset) {
                return new Element(storage, index, columns, offset);
            }

            @Override
            public BoundExpression read(int position, Type type, SourceSpan span) {
                return CollectionLowering.columnRead(storage, columns, position, index, false, type, span);
            }

            @Override
            public BoundStatement write(int position, BoundExpression value, SourceSpan span) {
                return CollectionLowering.columnWrite(storage, columns, position, index, value);
            }
        }
    }
}
