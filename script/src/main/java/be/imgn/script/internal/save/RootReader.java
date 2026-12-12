package be.imgn.script.internal.save;

import java.util.List;

/// Reads the `ROOTS` section of a save (milestone 7 design 4.7): the value of each module variable, in position
/// and declaration order, and of each host variable marked saved, in `HOST` order, each a sequence of one value
/// whose references may name any object; then the registry lists, each event at most once, in increasing schema
/// index, each list of the event's own active subscriptions, once each, in dispatch order (V10). Last, every object
/// and every Java value must be referenced, and every active subscription listed (V7, V10).
final class RootReader {

    /// The fewest bytes of a registry list: its event and its count.
    private static final int LIST_BYTES = 2;

    private final SaveInput input;
    private final SavedSchema schema;
    private final ObjectTable objects;
    private final SequenceReader sequences;

    RootReader(SaveInput input, SavedSchema schema, ObjectTable objects, SequenceReader sequences) {
        this.input = input;
        this.schema = schema;
        this.objects = objects;
        this.sequences = sequences;
    }

    /// Reads the section's content into `sink`.
    void read(List<SavedModule> modules, List<SavedHostVariable> hostVariables, SaveSink sink) {
        objects.allowReferencesBelow(objects.count());
        var context = input.context();
        for (var position = 0; position < modules.size(); position++) {
            var module = modules.get(position);
            context.setModule(module.name());
            var variables = module.variables();
            for (var index = 0; index < variables.size(); index++) {
                var variable = variables.get(index);
                context.setType(variable.type());
                context.setPart("variable", variable.name(), index);
                sink.moduleVariable(position, index);
                sequences.read(variable.type(), 1, sink);
            }
        }
        context.setModule(null);
        for (var index = 0; index < hostVariables.size(); index++) {
            var hostVariable = hostVariables.get(index);
            if (hostVariable.saved()) {
                context.setType(hostVariable.type());
                context.setPart("host variable", hostVariable.path(), index);
                sink.hostVariable(index);
                sequences.read(hostVariable.type(), 1, sink);
            }
        }
        context.setType(-1);
        readRegistryLists(sink);
        objects.checkComplete();
    }

    private void readRegistryLists(SaveSink sink) {
        var count = input.readCount(LIST_BYTES, "registry lists");
        var previousEvent = -1;
        for (var list = 0; list < count; list++) {
            input.context().setPart("registry list", null, list);
            var eventOffset = input.position();
            var event = input.readIndex(schema.events().size(), "event");
            if (event <= previousEvent) {
                throw input.failure(
                        eventOffset,
                        "the list of event " + event + " comes after the list of event " + previousEvent
                                + ": the lists are not in increasing event order");
            }
            previousEvent = event;
            var length = input.readCount(1, "subscriptions");
            var subscriptions = new int[length];
            var previousOwner = 0;
            for (var position = 0; position < length; position++) {
                var offset = input.position();
                var number = input.readVarint();
                previousOwner = objects.list(number, event, previousOwner, offset);
                subscriptions[position] = (int) number;
            }
            sink.registryList(event, subscriptions);
        }
        input.context().clearPart();
    }
}
