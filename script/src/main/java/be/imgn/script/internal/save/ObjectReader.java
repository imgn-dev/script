package be.imgn.script.internal.save;

import be.imgn.script.internal.runtime.support.ColumnStorage;
import be.imgn.script.internal.runtime.support.MapStorage;
import be.imgn.script.internal.runtime.support.ProbeBudget;
import be.imgn.script.internal.runtime.support.Subscription;
import java.util.Arrays;
import org.jspecify.annotations.Nullable;

/// Reads the `OBJECTS` section of a save (milestone 7 design 4.5, 4.6): a count, then each object in post-order,
/// its kind and its content. A list's or a map's type is a collection type of its kind, its length at most the
/// maximum (R2-m3); a map's keys are distinct (V9); a function value names a function of the schema and holds a
/// lambda's captures; a subscription is cancelled, or active on an event of the schema, owned by a saved module,
/// with a handler of the event's handler type. Every reference inside an object names an earlier one (V7, V11).
final class ObjectReader {

    /// The fewest bytes of an object: its kind and one more.
    private static final int OBJECT_BYTES = 2;

    /// The fewest bytes of a map entry: its key and its value.
    private static final int ENTRY_BYTES = 2;

    /// A handler type not looked up yet.
    private static final int UNKNOWN = -2;

    private final SaveInput input;
    private final SavedSchema schema;
    private final TypeTable table;
    private final ObjectTable objects;
    private final SequenceReader sequences;
    private final int moduleCount;
    private final ProbeBudget budget;
    private final SavedKeys keys = new SavedKeys();
    private final int[] handlerTypes;

    /// The identity table of a reload's round trip; `null` for a save.
    private @Nullable IdentityTable identities;

    ObjectReader(
            SaveInput input,
            SavedSchema schema,
            TypeTable table,
            ObjectTable objects,
            SequenceReader sequences,
            int moduleCount,
            ProbeBudget budget) {
        this.input = input;
        this.schema = schema;
        this.table = table;
        this.objects = objects;
        this.sequences = sequences;
        this.moduleCount = moduleCount;
        this.budget = budget;
        this.handlerTypes = new int[schema.events().size()];
        Arrays.fill(handlerTypes, UNKNOWN);
    }

    /// Makes this reader read the subscriptions a reload's round trip keeps by identity in `table` (plan
    /// refinement 9), if it is not `null`; returns this reader.
    ObjectReader withIdentities(@Nullable IdentityTable table) {
        this.identities = table;
        return this;
    }

    /// Reads the section's content into `sink`.
    void read(SaveSink sink) {
        var count = input.readCount(OBJECT_BYTES, "objects");
        objects.allocate(count);
        var context = input.context();
        for (var index = 0; index < count; index++) {
            context.setObject(index);
            context.setType(-1);
            context.clearPart();
            objects.allowReferencesBelow(index);
            readObject(index, sink);
            sink.endObject(index);
        }
        context.setObject(-1);
        context.setType(-1);
    }

    private void readObject(int index, SaveSink sink) {
        var offset = input.position();
        var kind = input.readByte();
        switch (kind) {
            case SaveFormat.OBJECT_LIST -> readList(index, offset, sink);
            case SaveFormat.OBJECT_MAP -> readMap(index, offset, sink);
            case SaveFormat.OBJECT_FUNCTION -> readFunction(index, offset, sink);
            case SaveFormat.OBJECT_SUBSCRIPTION -> readSubscription(index, offset, sink);
            case SaveFormat.OBJECT_COROUTINE ->
                throw input.failure(
                        offset, "a coroutine object: no format saves one, a coroutine being an entry of COROUTINES");
            default -> throw input.failure(offset, "unknown object kind " + kind);
        }
    }

    private int readCollectionType(int expectedKind, String what) {
        var offset = input.position();
        var type = input.readIndex(schema.types().size(), "type");
        var kind = schema.type(type).kind();
        var matches = expectedKind == SaveFormat.TYPE_MAP
                ? kind == SaveFormat.TYPE_MAP
                : kind == SaveFormat.TYPE_ARRAY || kind == SaveFormat.TYPE_LIST;
        if (!matches) {
            throw input.failure(offset, "the type of " + what + " is " + SavedTypeNames.nameOf(schema.types(), type));
        }
        input.context().setType(type);
        return type;
    }

    private void readList(int index, int offset, SaveSink sink) {
        var type = readCollectionType(SaveFormat.TYPE_LIST, "a list");
        var immortal = input.readFlag("an immortal");
        var length = input.readLength(ColumnStorage.maximumLength(), 1, "elements");
        objects.define(index, offset, SaveFormat.OBJECT_LIST, type);
        objects.setLength(index, length);
        sink.beginList(index, type, immortal, length);
        sequences.read(((SavedType.Sequence) schema.type(type)).element(), length, sink);
    }

    private void readMap(int index, int offset, SaveSink sink) {
        var type = readCollectionType(SaveFormat.TYPE_MAP, "a map");
        var map = (SavedType.MapOf) schema.type(type);
        var immortal = input.readFlag("an immortal");
        var count = input.readLength(MapStorage.maximumEntries(), ENTRY_BYTES, "entries");
        objects.define(index, offset, SaveFormat.OBJECT_MAP, type);
        objects.setLength(index, count);
        sink.beginMap(index, type, immortal, count);
        var keysOffset = input.position();
        input.context().setPart("keys");
        if (count < 2) {
            sequences.read(map.key(), count, sink);
        } else {
            keys.begin(count);
            sequences.read(map.key(), count, new SequenceTee(sink, keys));
            checkDistinct(keysOffset);
        }
        input.context().setPart("values");
        sequences.read(map.value(), count, sink);
    }

    /// Checks that the keys just read are distinct, within the probe budget (V9).
    private void checkDistinct(int keysOffset) {
        input.context().setPart("keys");
        var repeated = keys.findRepeated(budget);
        if (repeated == MapStorage.BUDGET_EXHAUSTED) {
            throw input.failure(keysOffset, "map with pathological key collisions");
        }
        if (repeated != MapStorage.KEYS_INDEXED) {
            throw input.failure(keysOffset, "the key of entry " + repeated + " repeats an earlier key");
        }
    }

    private void readFunction(int index, int offset, SaveSink sink) {
        var function = input.readIndex(schema.functions().size(), "function");
        objects.define(index, offset, SaveFormat.OBJECT_FUNCTION, function);
        var entry = schema.functions().get(function);
        input.context().setType(entry.type());
        sink.beginFunction(index, function);
        var captures = entry.captures();
        for (var position = 0; position < captures.size(); position++) {
            var capture = captures.get(position);
            input.context().setPart("capture", capture.name(), position);
            sequences.read(capture.type(), 1, sink);
        }
    }

    private void readSubscription(int index, int offset, SaveSink sink) {
        var flagOffset = input.position();
        var flag = input.readByte();
        switch (flag) {
            case SaveFormat.SUBSCRIPTION_CANCELLED -> {
                objects.defineSubscription(index, offset, false, -1, -1);
                sink.beginSubscription(index, false, -1, -1);
            }
            case SaveFormat.SUBSCRIPTION_ACTIVE -> readActiveSubscription(index, offset, sink);
            case SaveFormat.SUBSCRIPTION_KEPT_BY_IDENTITY -> readKeptSubscription(index, offset, flagOffset, sink);
            default -> throw input.failure(flagOffset, "unknown subscription state " + flag);
        }
    }

    private void readActiveSubscription(int index, int offset, SaveSink sink) {
        var event = input.readIndex(schema.events().size(), "event");
        var owner = input.readIndex(moduleCount, "module");
        var handlerTypeOffset = input.position();
        objects.defineSubscription(index, offset, true, event, owner);
        sink.beginSubscription(index, true, event, owner);
        input.context().setPart("handler");
        sequences.read(handlerType(event, handlerTypeOffset), 1, sink);
    }

    private void readKeptSubscription(int index, int offset, int flagOffset, SaveSink sink) {
        var table = identities;
        if (table == null) {
            throw input.failure(flagOffset, "a subscription kept by identity, which only a reload reads");
        }
        readActiveSubscription(index, offset, sink);
        var identityOffset = input.position();
        if (!(table.get(input.readIndex(table.size(), "identity")) instanceof Subscription subscription)) {
            throw input.failure(identityOffset, "the identity of a subscription is no subscription");
        }
        sink.subscriptionIdentity(index, subscription);
    }

    /// Returns the index of the handler type of `event`, its parameters without a result, which must be in the
    /// schema since the handler is of that type.
    private int handlerType(int event, int offset) {
        var known = handlerTypes[event];
        if (known == UNKNOWN) {
            var parameters = schema.events().get(event).parameterTypes();
            known = table.indexOf(new SavedType.Function(parameters, SavedType.Function.NO_RESULT));
            handlerTypes[event] = known;
        }
        if (known < 0) {
            throw input.failure(
                    offset,
                    "the schema has no function type for the handlers of the event "
                            + BoundedText.quoted(schema.events().get(event).path()));
        }
        return known;
    }
}
