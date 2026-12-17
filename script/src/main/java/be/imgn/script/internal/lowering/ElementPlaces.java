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
import be.imgn.script.internal.semantics.BuiltinTable;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.CollectionMember;
import be.imgn.script.internal.semantics.CollectionType;
import be.imgn.script.internal.semantics.ElementPlace;
import be.imgn.script.internal.semantics.ElementPlace.PlaceStep;
import be.imgn.script.internal.semantics.FieldPlace;
import be.imgn.script.internal.semantics.LocalVariable;
import be.imgn.script.internal.semantics.LocalVariable.LocalKind;
import be.imgn.script.internal.semantics.MapType;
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

/// The changes of places reached through elements and map values (milestone 5 design 1.4, 2.4, 2.6): `c[i] = v`,
/// `c[i] op= v`, `c[i].f = v`, `m[k] = v`, and the methods that change a list (`add`, `insert`, `removeAt`,
/// `swapRemove`, `removeLast`, `clear`) or a map (`remove`, `clear`), each lowered in 1.4's order:
///
/// 1. the indices and keys along the place's path, left to right, each once, into hidden locals;
/// 2. for `op=`, the current value of the place, its indices checked, which [BoundExpression.PlaceValue] reads;
/// 3. the value and the arguments, a collection among them owned (retained if borrowed, R1);
/// 4. the place **resolved** from its root: each collection on the path read from its holder and, when shared,
///    detached, the copy stored in the holder before the original is released (R8), then indexed, its index checked
///    again (or its key looked up: `key not found` when absent);
/// 5. the store (a collection element's old value released after, R2), or the method's change. `m[k] = v` stores
///    into the entry of `k`, reserving and publishing a new one when `k` is absent (design 4.4).
final class ElementPlaces {

    private static final String PATH_NAME = "path";

    private static final String COPY_NAME = "copy";

    private static final String CURRENT_NAME = "current";

    private static final String VALUE_NAME = "value";

    private static final String OLD_NAME = "old";

    private static final String LENGTH_NAME = "length";

    private static final String INDEX_NAME = "index";

    private static final String RESULT_NAME = "result";

    private static final String SLOT_NAME = "slot";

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
    /// `map[key] = value` inserts the key when it is absent; any other path through a map value traps then.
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
        if (!readsCurrent
                && !place.steps().isEmpty()
                && place.steps().getLast() instanceof PlaceStep.ElementStep(MapType map, var _)) {
            storeInMap(place, map, indices, value, statements, store.span());
            return statements;
        }
        var path = new ArrayList<BoundExpression>();
        var holder = resolve(place, indices, place.steps().size(), statements, store.span(), path);
        write(holder, place.type(), value, statements, store.span());
        addChanged(place, path, statements);
        return statements;
    }

    /// Returns `place.add(value)`, a value of type `()`: the element evaluated, the collection resolved, a slot
    /// reserved (growing it if full), the element's columns written there, then published (design 4.3).
    private BoundExpression add(BoundExpression.CollectionChange change) {
        requireMember(change, CollectionMember.ADD);
        var span = change.span();
        var place = change.place();
        var statements = new ArrayList<BoundStatement>();
        var indices = indices(place, statements);
        var value = indices == null ? null : evaluate(change.arguments().getFirst(), statements);
        if (indices == null || value == null) {
            return new BoundExpression.BlockValue(new BoundBlock(statements, null, false, span), BuiltinType.UNIT);
        }
        var path = new ArrayList<BoundExpression>();
        var storage = resolveCollection(place, indices, statements, span, path);
        var type = (CollectionType) place.type();
        statements.add(RuntimeCalls.statement(
                RuntimeCalls.call(CompilerRuntime.COLUMN_STORAGE_RESERVE_SLOT, BuiltinType.UNIT, span, storage)));
        var slot = CollectionLowering.hidden(
                LENGTH_NAME, BuiltinType.I32, statements, CollectionLowering.lengthOf(storage, span), span);
        var holder = new Holder.Element(storage, slot, collections.columnsOf(type.elementType()));
        writeFresh(holder, value, statements, span);
        statements.add(RuntimeCalls.statement(
                RuntimeCalls.call(CompilerRuntime.COLUMN_STORAGE_APPEND_SLOT, BuiltinType.UNIT, span, storage)));
        addChanged(place, path, statements);
        return new BoundExpression.BlockValue(new BoundBlock(statements, null, true, span), BuiltinType.UNIT);
    }

    /// Returns the call of a method that changes its collection and whose result holds no collection, of a scalar
    /// type or `()`: `add`, `insert`, `clear`, or `removeAt` or `swapRemove` of a list of scalars.
    BoundExpression change(BoundExpression.CollectionChange change) {
        return switch (change.member()) {
            case ADD -> add(change);
            case INSERT -> insert(change);
            case CLEAR -> clear(change);
            case REMOVE_AT, SWAP_REMOVE -> removeAt(change).scalarValue(change.type(), change.span());
            default -> throw new IllegalStateException("not a scalar change: " + change.member());
        };
    }

    /// Returns `place.insert(index, value)`, a value of type `()`: the index and the element evaluated, the
    /// collection resolved, a slot reserved (growing it if full), the index checked, the element's columns written
    /// beyond the length, then published at the index (design 4.3).
    private BoundExpression insert(BoundExpression.CollectionChange change) {
        var span = change.span();
        var place = change.place();
        var statements = new ArrayList<BoundStatement>();
        var indices = indices(place, statements);
        var position = indices == null
                ? null
                : collections.indexOperand(change.arguments().getFirst(), statements, true);
        var value = position == null ? null : evaluate(change.arguments().getLast(), statements);
        if (indices == null || position == null || value == null) {
            return unitValue(statements, false, span);
        }
        var path = new ArrayList<BoundExpression>();
        var storage = resolveCollection(place, indices, statements, span, path);
        statements.add(RuntimeCalls.statement(
                RuntimeCalls.call(CompilerRuntime.COLUMN_STORAGE_RESERVE_SLOT, BuiltinType.UNIT, span, storage)));
        var checked = CollectionLowering.hidden(
                INDEX_NAME,
                BuiltinType.I32,
                statements,
                RuntimeCalls.call(
                        CompilerRuntime.COLUMN_STORAGE_CHECK_INSERT_INDEX, BuiltinType.I32, span, storage, position),
                span);
        var slot = CollectionLowering.hidden(
                LENGTH_NAME, BuiltinType.I32, statements, CollectionLowering.lengthOf(storage, span), span);
        var type = (CollectionType) place.type();
        writeFresh(
                new Holder.Element(storage, slot, collections.columnsOf(type.elementType())), value, statements, span);
        statements.add(RuntimeCalls.statement(RuntimeCalls.call(
                CompilerRuntime.COLUMN_STORAGE_INSERT_SLOT, BuiltinType.UNIT, span, storage, checked)));
        addChanged(place, path, statements);
        return unitValue(statements, true, span);
    }

    /// Returns `place.clear()`, a value of type `()`: the collection resolved, then cleared, which releases the
    /// collections its elements held (design 4.3).
    private BoundExpression clear(BoundExpression.CollectionChange change) {
        var span = change.span();
        var place = change.place();
        var statements = new ArrayList<BoundStatement>();
        var indices = indices(place, statements);
        if (indices == null) {
            return unitValue(statements, false, span);
        }
        var path = new ArrayList<BoundExpression>();
        var storage = resolveCollection(place, indices, statements, span, path);
        statements.add(RuntimeCalls.statement(
                RuntimeCalls.onStorage(CompilerRuntime.COLUMN_STORAGE_CLEAR, BuiltinType.UNIT, span, storage)));
        addChanged(place, path, statements);
        return unitValue(statements, true, span);
    }

    private static BoundExpression unitValue(List<BoundStatement> statements, boolean completes, SourceSpan span) {
        return new BoundExpression.BlockValue(new BoundBlock(statements, null, completes, span), BuiltinType.UNIT);
    }

    /// Returns `place.removeAt(index)` or `place.swapRemove(index)` taken apart: the index evaluated, the
    /// collection resolved, the index checked, then the element read into hidden locals that count nothing,
    /// before the removal, whose checks come before any change. The element's collections move to owned locals
    /// only once the removal returned, as the storage no longer holds them (plan refinement 13).
    Expansion removeAt(BoundExpression.CollectionChange change) {
        if (!change.member().removesAtIndex()) {
            throw new IllegalStateException("not a removal at an index: " + change.member());
        }
        var span = change.span();
        var place = change.place();
        var statements = new ArrayList<BoundStatement>();
        var indices = indices(place, statements);
        var position = indices == null
                ? null
                : collections.indexOperand(change.arguments().getFirst(), statements, true);
        if (indices == null || position == null) {
            return Expansion.never(statements);
        }
        var path = new ArrayList<BoundExpression>();
        var storage = resolveCollection(place, indices, statements, span, path);
        var checked = collections.checkedIndex(storage, position, statements, span);
        var columns = collections.columnsOf(change.type());
        var scalars = layouts.layoutOf(change.type()).scalars();
        var results = new ArrayList<BoundExpression>();
        for (var column = 0; column < scalars.size(); column++) {
            var scalarType = scalars.get(column).type();
            var read = CollectionLowering.columnRead(storage, columns, column, checked, false, scalarType, span);
            results.add(CollectionLowering.hidden(RESULT_NAME, scalarType, statements, read, span));
        }
        var removal = change.member() == CollectionMember.REMOVE_AT
                ? CompilerRuntime.COLUMN_STORAGE_REMOVE_AT
                : CompilerRuntime.COLUMN_STORAGE_SWAP_REMOVE;
        statements.add(RuntimeCalls.statement(RuntimeCalls.call(removal, BuiltinType.UNIT, span, storage, checked)));
        addChanged(place, path, statements);
        return lowerer.ownership().adoptResult(Expansion.of(results).after(statements), change.type());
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
        var path = new ArrayList<BoundExpression>();
        var storage = resolveCollection(place, indices, statements, span, path);
        var length = CollectionLowering.hidden(
                LENGTH_NAME, BuiltinType.I32, statements, CollectionLowering.lengthOf(storage, span), span);
        var option = (OptionType) change.type();
        var results = collections.optionResults(option, statements, span);
        var last = difference(length, RuntimeCalls.integer(1, span), span);
        var removal = new ArrayList<BoundStatement>();
        var index = CollectionLowering.hidden(LENGTH_NAME, BuiltinType.I32, removal, last, span);
        var noOwners = Collections.<@Nullable LocalVariable>nCopies(results.size(), null);
        removal.addAll(collections.someOf(
                option, results, noOwners, storage, collections.columnsOf(option.valueType()), index, span));
        removal.add(RuntimeCalls.statement(
                RuntimeCalls.call(CompilerRuntime.COLUMN_STORAGE_REMOVE_LAST, BuiltinType.UNIT, span, storage)));
        addChanged(place, path, removal);
        var notEmpty = new BoundExpression.Binary(
                BoundBinaryOperator.I32_GREATER, length, RuntimeCalls.integer(0, span), BuiltinType.BOOL, span, span);
        statements.add(new BoundStatement.If(
                List.of(new BoundIfArm(notEmpty, new BoundBlock(removal, null, true, span))), null, true, span));
        var value = Expansion.of(CollectionLowering.readsOf(results, span));
        return lowerer.ownership().adoptResult(value.after(statements), option);
    }

    /// Adds to `statements` `map[key] = value` at the end of `place`, whose last step is the value of a key of a map
    /// of type `map`: the path to the map resolved, then the value stored under the key (design 1.3, 4.4).
    private void storeInMap(
            ElementPlace place,
            MapType map,
            List<List<BoundExpression>> indices,
            Evaluated value,
            List<BoundStatement> statements,
            SourceSpan span) {
        var path = new ArrayList<BoundExpression>();
        var holder = resolve(place, indices, place.steps().size() - 1, statements, span, path);
        var storage = unique(holder, holder.offset(), map, statements, span);
        path.add(storage);
        storeUnderKey(storage, map, indices.getLast(), value, statements, span);
        addChanged(place, path, statements);
    }

    /// Adds to `statements` the store of `value` under the key `key` of `storage`, a resolved map of type
    /// `map`: the value of a present key replaced in place, keeping its position (R2); for an absent key, an
    /// entry reserved by `$slot$n`, which writes the key, the value written there, then the entry published
    /// (design 4.4, R8).
    private void storeUnderKey(
            BoundExpression storage,
            MapType map,
            List<BoundExpression> key,
            Evaluated value,
            List<BoundStatement> statements,
            SourceSpan span) {
        var slot = CollectionLowering.hidden(
                SLOT_NAME, BuiltinType.I32, statements, MapLowering.slot(storage, map, key, span), span);
        var columns = collections.elementColumns(map);
        var replacement = new ArrayList<BoundStatement>();
        write(new Holder.Element(storage, slot, columns), map.valueType(), value, replacement, span);
        var insertion = new ArrayList<BoundStatement>();
        var reserved = difference(RuntimeCalls.integer(-1, span), slot, span);
        var entry = CollectionLowering.hidden(INDEX_NAME, BuiltinType.I32, insertion, reserved, span);
        writeFresh(new Holder.Element(storage, entry, columns), value, insertion, span);
        insertion.add(RuntimeCalls.statement(
                RuntimeCalls.call(CompilerRuntime.MAP_STORAGE_APPEND_ENTRY, BuiltinType.UNIT, span, storage)));
        var present = new BoundExpression.Binary(
                BoundBinaryOperator.I32_GREATER_OR_EQUAL,
                slot,
                RuntimeCalls.integer(0, span),
                BuiltinType.BOOL,
                span,
                span);
        statements.add(new BoundStatement.If(
                List.of(new BoundIfArm(present, new BoundBlock(replacement, null, true, span))),
                new BoundBlock(insertion, null, true, span),
                true,
                span));
    }

    /// Adds to `statements` entry `entry` of `literal`, written into `storage`, the literal's new map of type `map`:
    /// the key, then the value evaluated, then stored as `map[key] = value` would, so that a key written twice
    /// keeps its first position and its last value (design 1.2). Returns whether the evaluation completes normally.
    boolean literalEntry(
            BoundExpression storage,
            MapType map,
            BoundExpression.MapLiteral literal,
            int entry,
            List<BoundStatement> statements) {
        var span = literal.keys().get(entry).span();
        var key = collections.maps().keyOperand(literal.keys().get(entry), statements);
        var value = key == null ? null : evaluate(literal.values().get(entry), statements);
        if (key == null || value == null) {
            return false;
        }
        storeUnderKey(storage, map, key, value, statements, span);
        return true;
    }

    /// Returns `place.remove(key)` taken apart: the key evaluated, the map resolved, the key's entry found, and, when
    /// present, its value read into hidden locals that count nothing (`Some`, or `None` when absent); then the
    /// removal, whose pinned and lent checks come before any change, even for an absent key. The value's
    /// collections move to owned locals only once the removal returned (plan refinement 13).
    Expansion remove(BoundExpression.CollectionChange change) {
        requireMember(change, CollectionMember.REMOVE);
        var span = change.span();
        var place = change.place();
        var map = (MapType) place.type();
        var statements = new ArrayList<BoundStatement>();
        var indices = indices(place, statements);
        var key = indices == null
                ? null
                : collections.maps().keyOperand(change.arguments().getFirst(), statements);
        if (indices == null || key == null) {
            return Expansion.never(statements);
        }
        var path = new ArrayList<BoundExpression>();
        var storage = resolveCollection(place, indices, statements, span, path);
        var entry = CollectionLowering.hidden(
                INDEX_NAME, BuiltinType.I32, statements, MapLowering.find(storage, map, key, span), span);
        var option = (OptionType) change.type();
        var results = collections.optionResults(option, statements, span);
        var noOwners = Collections.<@Nullable LocalVariable>nCopies(results.size(), null);
        var some = collections.someOf(option, results, noOwners, storage, collections.elementColumns(map), entry, span);
        var present = new BoundExpression.Binary(
                BoundBinaryOperator.I32_GREATER_OR_EQUAL,
                entry,
                RuntimeCalls.integer(0, span),
                BuiltinType.BOOL,
                span,
                span);
        statements.add(new BoundStatement.If(
                List.of(new BoundIfArm(present, new BoundBlock(some, null, true, span))), null, true, span));
        statements.add(RuntimeCalls.statement(
                RuntimeCalls.call(CompilerRuntime.MAP_STORAGE_REMOVE_ENTRY, BuiltinType.UNIT, span, storage, entry)));
        addChanged(place, path, statements);
        var value = Expansion.of(CollectionLowering.readsOf(results, span));
        return lowerer.ownership().adoptResult(value.after(statements), option);
    }

    /// Returns the entry that `index`, the scalars of an index or a key of the path, names in `storage`, a collection
    /// of type `collection`, in a hidden local declared in `statements`: an index checked against the length
    /// (`index out of bounds`), or the entry of a present key (`key not found`).
    private BoundExpression entryOf(
            BoundExpression storage,
            CollectionType collection,
            List<BoundExpression> index,
            List<BoundStatement> statements,
            SourceSpan span) {
        if (collection instanceof MapType map) {
            return collections.maps().foundEntry(storage, map, index, statements, span);
        }
        return collections.checkedIndex(storage, index.getFirst(), statements, span);
    }

    /// Returns a list of `index` alone, or `null` for `null`.
    private static @Nullable List<BoundExpression> singleton(@Nullable BoundExpression index) {
        return index == null ? null : List.of(index);
    }

    private static void requireMember(BoundExpression.CollectionChange change, CollectionMember member) {
        if (change.member() != member) {
            throw new IllegalStateException("not '" + member.memberName() + "': " + change.member());
        }
    }

    /// Evaluates the indices and keys of `place`'s path into `statements`, each once (step 1), and returns them, each
    /// as its scalars (an index has one), or `null` when one cannot complete normally.
    @Nullable
    List<List<BoundExpression>> indices(ElementPlace place, List<BoundStatement> statements) {
        var indices = new ArrayList<List<BoundExpression>>();
        for (var step : place.steps()) {
            if (step instanceof PlaceStep.ElementStep element) {
                var index = element.collection() instanceof MapType
                        ? collections.maps().keyOperand(element.index(), statements)
                        : singleton(collections.indexOperand(element.index(), statements, false));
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
        if (layouts.holdsCounted(value.type())) {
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
            ElementPlace place, List<List<BoundExpression>> indices, List<BoundStatement> statements, SourceSpan span) {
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
            ElementPlace place, List<List<BoundExpression>> indices, List<BoundStatement> statements, SourceSpan span) {
        var holder = follow(place, indices, statements, span);
        var type = (CollectionType) place.type();
        return CollectionLowering.hidden(PATH_NAME, type, statements, holder.read(holder.offset(), type, span), span);
    }

    /// Follows the path of `place` into `statements` without resolving it, each index checked, and returns the
    /// holder of the place it reaches, with the offset of its first scalar.
    private Holder follow(
            ElementPlace place, List<List<BoundExpression>> indices, List<BoundStatement> statements, SourceSpan span) {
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
                    var index = entryOf(storage, collection, indices.get(nextIndex++), statements, span);
                    holder = new Holder.Element(storage, index, collections.elementColumns(collection));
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
            ElementPlace place, List<List<BoundExpression>> indices, List<BoundStatement> statements, SourceSpan span) {
        var resolved = new ArrayList<BoundExpression>();
        var holder = resolve(place, indices, place.steps().size(), statements, span, resolved);
        resolved.add(unique(holder, holder.offset(), (CollectionType) place.type(), statements, span));
        return resolved;
    }

    /// Resolves the first `stepCount` steps of `place`'s path (step 4) into `statements`, and returns the
    /// holder of the place they reach, with the offset of its first scalar; adds to `resolved` each storage on
    /// the path, made unique, root first.
    private Holder resolve(
            ElementPlace place,
            List<List<BoundExpression>> indices,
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
                    var index = entryOf(storage, collection, indices.get(nextIndex++), statements, span);
                    holder = new Holder.Element(storage, index, collections.elementColumns(collection));
                    type = collection.elementType();
                    offset = 0;
                }
            }
        }
        return holder.at(offset);
    }

    /// Resolves the whole path of `place`, a collection a method changes, and returns its storage, made unique;
    /// adds to `path` each storage on the path, that one last.
    private BoundExpression resolveCollection(
            ElementPlace place,
            List<List<BoundExpression>> indices,
            List<BoundStatement> statements,
            SourceSpan span,
            List<BoundExpression> path) {
        var holder = resolve(place, indices, place.steps().size(), statements, span, path);
        var storage = unique(holder, holder.offset(), (CollectionType) place.type(), statements, span);
        path.add(storage);
        return storage;
    }

    /// Adds to `statements` the borrow checker's record that a change of `place` changed each storage on its
    /// path, `path` (the storages its resolution reached, root first): in value terms, a change of a collection
    /// changes every collection that holds it, so a borrowed reference to any of them must see it (design 13).
    /// For a place rooted at a `for var` alias, the storages on the alias's own path come first. Nothing
    /// without the checker.
    void addChanged(ElementPlace place, List<BoundExpression> path, List<BoundStatement> statements) {
        if (!frames.borrowChecks()) {
            return;
        }
        if (place.root() instanceof FieldPlace.PlaceRoot.LocalRoot(var root)) {
            var alias = collections.aliases().of(root);
            if (alias != null) {
                for (var storage : alias.path()) {
                    addIfPresent(statements, frames.changed(RuntimeCalls.read(storage, root.declarationSpan())));
                }
            }
        }
        for (var storage : path) {
            addIfPresent(statements, frames.changed(storage));
        }
    }

    /// Reads the collection at `offset` of `holder` into a hidden local, and detaches it when it is shared: the copy
    /// is stored in the holder, then the original released (design 2.4, R8). Returns the read of that local. A host
    /// array is never shared, since its VM holds it and a store copies it (it is always pinned, R1): it is checked
    /// not lent instead, which a detach would trap on (design 6.3).
    private BoundExpression unique(
            Holder holder, int offset, CollectionType type, List<BoundStatement> statements, SourceSpan span) {
        var storage = CollectionLowering.hidden(PATH_NAME, type, statements, holder.read(offset, type, span), span);
        if (holder instanceof Holder.HostArray) {
            // Stack: empty; the call traps if a call or a loop borrowed the host array.
            statements.add(RuntimeCalls.statement(
                    RuntimeCalls.call(CompilerRuntime.COLUMN_STORAGE_CHECK_NOT_LENT, BuiltinType.UNIT, span, storage)));
            return storage;
        }
        var copy = new LocalVariable(COPY_NAME, type, LocalKind.HIDDEN, span);
        var copyRead = RuntimeCalls.read(copy, span);
        var detach = new ArrayList<BoundStatement>();
        detach.add(new BoundStatement.VariableDeclaration(
                copy, RuntimeCalls.onStorage(CompilerRuntime.COLUMN_STORAGE_DETACH, type, span, storage), span));
        detach.add(holder.write(offset, copyRead, span));
        detach.add(RuntimeCalls.releaseValue(storage));
        detach.add(new BoundStatement.Assignment(((BoundExpression.LocalRead) storage).variable(), copyRead, span));
        var shared = RuntimeCalls.onStorage(CompilerRuntime.COLUMN_STORAGE_IS_SHARED, BuiltinType.BOOL, span, storage);
        statements.add(new BoundStatement.If(
                List.of(new BoundIfArm(shared, new BoundBlock(detach, null, true, span))), null, true, span));
        return storage;
    }

    /// Writes `value`, of type `type`, at the place `holder` reaches (step 5): the collections it holds replace
    /// those held there, each checked replaceable before the first store (design 5.4 rule 3), and released after
    /// the store (R2).
    private void write(Holder holder, Type type, Evaluated value, List<BoundStatement> statements, SourceSpan span) {
        var olds = new ArrayList<BoundExpression>();
        var placeTypes = lowerer.ownership().scalarTypesOf(type);
        for (var position : lowerer.ownership().countedPositions(type)) {
            // The place's layout types the old scalar: the new value's may be a `null` of no storage class.
            var oldType = placeTypes.get(position);
            var old = holder.read(holder.offset() + position, oldType, span);
            olds.add(CollectionLowering.hidden(OLD_NAME, oldType, statements, old, span));
        }
        for (var old : olds) {
            RuntimeCalls.addReplaceableCheck(statements, old);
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

    /// Returns `left - right` for an index or entry this lowering computes, whose difference always fits: the
    /// wrapping subtraction, a plain `isub` rather than the trapping operator.
    private static BoundExpression difference(BoundExpression left, BoundExpression right, SourceSpan span) {
        return new BoundExpression.BuiltinCall(BuiltinTable.wrappingI32("wrappingSub"), List.of(left, right), span);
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

    /// What holds the scalars of a place: the root variable's locals or cells, a host array, or an element of a
    /// storage; `offset`
    /// is the position of the place's first scalar among them.
    private sealed interface Holder {

        int offset();

        Holder at(int offset);

        /// Returns the read of the scalar at `position`, of type `type`.
        BoundExpression read(int position, Type type, SourceSpan span);

        /// Returns the store of `value` into the scalar at `position`.
        BoundStatement write(int position, BoundExpression value, SourceSpan span);

        /// The scalars of the root variable of a path.
        record Root(List<ScalarPlace> places, List<BoundExpression> reads, int offset) implements Holder {

            /// Returns the holder of the scalars of `root`: its locals or cells, or, for a `for var` alias, the
            /// element it is, at its loop's counter.
            static Holder of(ElementPlaces owner, FieldPlace.PlaceRoot root, SourceSpan span) {
                if (root instanceof FieldPlace.PlaceRoot.HostArrayRoot(var path, var signature)) {
                    return new HostArray(new BoundExpression.HostArrayRead(path, signature, span), 0);
                }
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
        }

        /// A host array, the root of a path: the VM's storage of it, which is never replaced (design 6.3).
        record HostArray(BoundExpression storageRead, int offset) implements Holder {

            @Override
            public Holder at(int offset) {
                return new HostArray(storageRead, offset);
            }

            @Override
            public BoundExpression read(int position, Type type, SourceSpan span) {
                return storageRead;
            }

            @Override
            public BoundStatement write(int position, BoundExpression value, SourceSpan span) {
                throw new IllegalStateException("a host array is never replaced: " + storageRead);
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
