package be.imgn.script.internal.save;

import be.imgn.script.internal.layout.ColumnLayout;
import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.runtime.support.ColumnStorage;
import be.imgn.script.internal.runtime.support.FunctionValue;
import be.imgn.script.internal.runtime.support.MapStorage;
import be.imgn.script.internal.runtime.support.Subscription;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.CollectionType;
import be.imgn.script.internal.semantics.FunctionType;
import be.imgn.script.internal.semantics.MapType;
import be.imgn.script.internal.semantics.Type;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/// The sequences inside each kind of object of a save (milestone 7 design 4.5), which both of the writer's
/// passes walk in the same order: an array's or a list's elements; a map's live keys, then its values, in
/// insertion order; a function value's captures as one value of its lambda's logical captures; an active
/// subscription's handler.
final class ObjectContents {

    /// The most characters of a map key's text in a path (plan refinement 14).
    private static final int KEY_TEXT_LENGTH = 40;

    private static final String TRUNCATION = "…";

    private final VmStateView view;
    private final SaveSchema schema;
    private final Layouts layouts;
    private final SequenceWalker walker;

    /// Each event's registry, by path. Looked up only, never iterated.
    private final Map<String, VmStateView.RegistryState> registries = new HashMap<>();

    /// The columns of the storages of each collection type met so far. Looked up only, never iterated.
    private final Map<Type, ColumnLayout> columnLayouts = new HashMap<>();

    ObjectContents(VmStateView view, SaveSchema schema, Layouts layouts) {
        this.view = view;
        this.schema = schema;
        this.layouts = layouts;
        this.walker = new SequenceWalker(layouts);
        for (var registry : view.registries()) {
            registries.put(registry.path(), registry);
        }
    }

    /// Returns the walker of sequences, for the roots.
    SequenceWalker walker() {
        return walker;
    }

    /// Walks the sequences inside `object` into `sink`.
    void walk(WalkedObject object, SequenceSink sink) {
        switch (object.object()) {
            case ColumnStorage list -> walkElements(object, list, sink);
            case MapStorage map -> walkEntries(object, map, sink);
            case FunctionValue value -> walkCaptures(object, value, sink);
            case Subscription subscription -> walkHandler(object, subscription, sink);
            default ->
                throw new IllegalStateException(
                        "cannot save: an object of " + object.object().getClass());
        }
    }

    private void walkElements(WalkedObject object, ColumnStorage list, SequenceSink sink) {
        var elementType = ((CollectionType) object.type()).elementType();
        var layout = columnLayoutOf(object.type());
        var entries = SequenceWalker.Field.consecutiveSlots(0, list.length());
        var field = SequenceWalker.Field.whole(elementType, layout.columns().size());
        SequencePath holder = entry -> object.path() + "[" + entry + "]";
        walker.walk(List.of(field), new StorageScalars(list, layout), entries, holder, sink);
    }

    private void walkEntries(WalkedObject object, MapStorage map, SequenceSink sink) {
        var type = (MapType) object.type();
        var layout = columnLayoutOf(type);
        var keyCount = layout.keyColumns();
        var valueCount = layout.columns().size() - keyCount;
        var source = new StorageScalars(map, layout);
        var entries = liveEntries(map);
        SequencePath holder = entry -> object.path() + "[" + keyTextOf(map, entry) + "]";
        var key = new SequenceWalker.Field(null, type.keyType(), SequenceWalker.Field.consecutiveSlots(0, keyCount));
        walker.walk(List.of(key), source, entries, holder, sink);
        var valueSlots = SequenceWalker.Field.consecutiveSlots(keyCount, valueCount);
        var value = new SequenceWalker.Field(null, type.valueType(), valueSlots);
        walker.walk(List.of(value), source, entries, holder, sink);
    }

    /// Returns the positions of the live entries of `map`, in insertion order.
    static int[] liveEntries(MapStorage map) {
        var entries = new int[map.length()];
        var next = 0;
        for (var entry = 0; entry < map.entryCount(); entry++) {
            if (map.isLive(entry)) {
                entries[next] = entry;
                next++;
            }
        }
        return entries;
    }

    private String keyTextOf(MapStorage map, int entry) {
        var text = view.keyText(map, entry);
        return text.length() > KEY_TEXT_LENGTH ? text.substring(0, KEY_TEXT_LENGTH) + TRUNCATION : text;
    }

    private void walkCaptures(WalkedObject object, FunctionValue value, SequenceSink sink) {
        var identity = value.slot().identity();
        var function = schema.function(schema.functionIndex(identity, (FunctionType) object.type(), false));
        var captures = function.captures();
        if (captures.isEmpty()) {
            return;
        }
        var fields = new ArrayList<SequenceWalker.Field>();
        var slot = 0;
        for (var capture : captures) {
            var count = layouts.layoutOf(capture.type()).scalarCount();
            fields.add(new SequenceWalker.Field(
                    capture.name(), capture.type(), SequenceWalker.Field.consecutiveSlots(slot, count)));
            slot += count;
        }
        SequencePath holder = _ -> object.path();
        walker.walk(fields, new CaptureScalars(value, captures, layouts), new int[1], holder, sink);
    }

    private void walkHandler(WalkedObject object, Subscription subscription, SequenceSink sink) {
        var handler = subscription.value();
        if (handler == null) {
            return;
        }
        var field = new SequenceWalker.Field("handler", handlerTypeOf(subscription), new int[1]);
        SequencePath holder = _ -> object.path();
        walker.walk(List.of(field), new ReferenceScalars(handler), new int[1], holder, sink);
    }

    /// Returns the type of the handlers of the event of `subscription`: its parameter types, no result.
    FunctionType handlerTypeOf(Subscription subscription) {
        var registry = registries.get(subscription.eventPath());
        if (registry == null) {
            throw new IllegalStateException("cannot save: no event '" + subscription.eventPath() + "'");
        }
        return new FunctionType(registry.parameterTypes(), BuiltinType.UNIT);
    }

    private ColumnLayout columnLayoutOf(Type type) {
        var layout = columnLayouts.get(type);
        if (layout == null) {
            layout = type instanceof MapType map
                    ? ColumnLayout.ofMap(map, layouts)
                    : ColumnLayout.of(((CollectionType) type).elementType(), layouts);
            columnLayouts.put(type, layout);
        }
        return layout;
    }
}
