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
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.LocalVariable;
import be.imgn.script.internal.semantics.MapType;
import be.imgn.script.internal.semantics.OptionType;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.syntax.SourceSpan;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// Lowers the reads of maps and their literals (milestone 5 design 1.2, 1.3, 4.4, 5.3): a key is evaluated into its
/// scalars, then looked up by the unit's helper `$find$n` of the map type ([BoundExpression.HelperCall]), which returns
/// its entry or `-1`; a map value is then read from the value's columns at that entry, as an element is at its index.
/// The changes of maps (`map[key] = v`, `remove`, `clear`, and the entries of a literal) are [ElementPlaces]'s.
final class MapLowering {

    private static final String KEY_NAME = "key";

    private static final String ENTRY_NAME = "entry";

    private final Lowerer lowerer;
    private final ScalarExpansion expansion;
    private final OwnershipFrames frames;
    private final CollectionLowering collections;
    private final Layouts layouts;

    MapLowering(Lowerer lowerer, ScalarExpansion expansion, OwnershipFrames frames, CollectionLowering collections) {
        this.lowerer = lowerer;
        this.expansion = expansion;
        this.frames = frames;
        this.collections = collections;
        this.layouts = expansion.layouts();
    }

    /// Returns the call of `$find$n` of `map` for `key`, the scalars of a key, in `storage`: the key's entry, or `-1`.
    static BoundExpression find(BoundExpression storage, MapType map, List<BoundExpression> key, SourceSpan span) {
        return helperCall(BoundExpression.CollectionHelper.FIND, storage, map, key, span);
    }

    /// Returns the call of `$slot$n` of `map` for `key` in `storage`: the entry of a present key, or `-1 - entry` of
    /// an entry reserved for an absent one, whose key it wrote.
    static BoundExpression slot(BoundExpression storage, MapType map, List<BoundExpression> key, SourceSpan span) {
        return helperCall(BoundExpression.CollectionHelper.SLOT, storage, map, key, span);
    }

    private static BoundExpression helperCall(
            BoundExpression.CollectionHelper helper,
            BoundExpression storage,
            MapType map,
            List<BoundExpression> key,
            SourceSpan span) {
        var operands = new ArrayList<BoundExpression>();
        operands.add(storage);
        operands.addAll(key);
        return new BoundExpression.HelperCall(helper, map, operands, span);
    }

    /// Lowers `key`, a map key, into `statements`, and returns its scalars in layout order, each a literal or a read
    /// of a local that nothing assigns later; or `null` when its evaluation cannot complete normally.
    @Nullable
    List<BoundExpression> keyOperand(BoundExpression key, List<BoundStatement> statements) {
        var span = key.span();
        Expansion scalars;
        if (Layouts.isCompound(key.type())) {
            scalars = expansion.expand(key);
        } else {
            var lowered = lowerer.lowerExpression(key);
            scalars = completes(lowered)
                    ? Expansion.of(List.of(lowered))
                    : Expansion.never(List.of(asStatement(lowered, span)));
        }
        statements.addAll(scalars.prelude());
        if (!scalars.completes()) {
            return null;
        }
        var reads = new ArrayList<BoundExpression>();
        for (var scalar : scalars.scalars()) {
            reads.add(
                    Purity.isPure(scalar)
                            ? scalar
                            : CollectionLowering.hidden(KEY_NAME, scalar.type(), statements, scalar, span));
        }
        return reads;
    }

    /// Returns the entry of `key` in `storage`, a map of type `map`, in a hidden local declared in `statements`; a
    /// `key not found` trap when it is absent.
    BoundExpression foundEntry(
            BoundExpression storage,
            MapType map,
            List<BoundExpression> key,
            List<BoundStatement> statements,
            SourceSpan span) {
        var found = RuntimeCalls.call(
                CompilerRuntime.MAP_STORAGE_CHECK_FOUND, BuiltinType.I32, span, storage, find(storage, map, key, span));
        return CollectionLowering.hidden(ENTRY_NAME, BuiltinType.I32, statements, found, span);
    }

    /// `map.contains(key)`: whether `$find$n` finds the key.
    BoundExpression contains(BoundExpression.CollectionCall call) {
        var span = call.span();
        var map = (MapType) call.receiver().type();
        var keyArgument = call.arguments().getFirst();
        var frame = frames.openOperation(List.of(call.receiver(), keyArgument), false, span);
        var statements = new ArrayList<BoundStatement>();
        var storage = collections.storageOperand(call.receiver(), statements);
        var key = storage == null ? null : keyOperand(keyArgument, statements);
        if (storage == null || key == null) {
            var never = new BoundBlock(statements, null, false, span);
            return frames.close(frame, new BoundExpression.BlockValue(never, BuiltinType.BOOL));
        }
        var found = isEntry(find(storage, map, key, span), span);
        var value = statements.isEmpty()
                ? found
                : new BoundExpression.BlockValue(new BoundBlock(statements, found, true, span), BuiltinType.BOOL);
        return frames.close(frame, value);
    }

    /// `map.get(key)`: `Some` of the key's value when `$find$n` finds it, `None` otherwise. The value's collections
    /// are read through their source, which covers them only for the read, so they are retained into owned locals
    /// of the enclosing frame (design 2.3).
    Expansion get(BoundExpression.CollectionCall call) {
        var span = call.span();
        var receiver = call.receiver();
        var keyArgument = call.arguments().getFirst();
        var map = (MapType) receiver.type();
        var option = (OptionType) call.type();
        var owners = new ArrayList<@Nullable LocalVariable>();
        for (var scalar : layouts.layoutOf(option).scalars()) {
            owners.add(
                    lowerer.ownership().holdsCollection(scalar.type()) ? frames.ownedTemp(scalar.type(), span) : null);
        }
        var frame = frames.openOperation(List.of(receiver, keyArgument), false, span);
        var statements = new ArrayList<BoundStatement>();
        var storage = collections.storageOperand(receiver, statements);
        var key = storage == null ? null : keyOperand(keyArgument, statements);
        if (storage == null || key == null) {
            return frames.closeExpansion(frame, Expansion.never(statements));
        }
        var entry =
                CollectionLowering.hidden(ENTRY_NAME, BuiltinType.I32, statements, find(storage, map, key, span), span);
        var results = collections.optionResults(option, statements, span);
        var some = collections.someOf(option, results, owners, storage, collections.elementColumns(map), entry, span);
        statements.add(new BoundStatement.If(
                List.of(new BoundIfArm(isEntry(entry, span), new BoundBlock(some, null, true, span))),
                null,
                true,
                span));
        var reads = CollectionLowering.readsOf(results, owners, span);
        return frames.closeExpansion(frame, new Expansion(statements, reads, true));
    }

    /// `[k1: v1, k2: v2]`: a new map with room for its entries, held by a counted local, then each entry evaluated
    /// and stored as `map[key] = value` would, in order, in a frame of its own (design 1.2, 2.6, literals).
    CollectionLowering.Value literal(BoundExpression.MapLiteral literal) {
        var span = literal.span();
        var type = literal.type();
        var columns = ColumnLayout.ofMap(type, layouts);
        var owner = frames.ownedTemp(type, span);
        var statements = new ArrayList<BoundStatement>();
        var capacity = RuntimeCalls.integer(literal.keys().size(), span);
        statements.add(new BoundStatement.Assignment(
                owner, new BoundExpression.NewStorage(columns.descriptor(), capacity, type, span), span));
        var storage = RuntimeCalls.read(owner, span);
        for (var entry = 0; entry < literal.keys().size(); entry++) {
            var frame = frames.open(literal.keys().get(entry).span());
            var entryStatements = new ArrayList<BoundStatement>();
            var completed = collections.places().literalEntry(storage, type, literal, entry, entryStatements);
            statements.addAll(frames.closeStatements(frame, entryStatements));
            if (!completed || !Completion.endsNormally(statements)) {
                return CollectionLowering.Value.never(statements, type);
            }
        }
        return CollectionLowering.Value.owned(statements, owner, span);
    }

    /// Returns whether `entry`, a result of `$find$n`, names an entry: `entry >= 0`.
    private static BoundExpression isEntry(BoundExpression entry, SourceSpan span) {
        return new BoundExpression.Binary(
                BoundBinaryOperator.I32_GREATER_OR_EQUAL,
                entry,
                RuntimeCalls.integer(0, span),
                BuiltinType.BOOL,
                span,
                span);
    }

    /// Returns the type of the scalars of a key of `map`, in layout order.
    List<Type> keyScalarTypes(MapType map) {
        var types = new ArrayList<Type>();
        for (var scalar : layouts.layoutOf(map.keyType()).scalars()) {
            types.add(scalar.type());
        }
        return types;
    }
}
