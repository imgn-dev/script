package be.imgn.script.internal.save;

import be.imgn.script.internal.layout.ColumnLayout;
import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.runtime.support.ColumnStorage;
import be.imgn.script.internal.runtime.support.FunctionValue;
import be.imgn.script.internal.runtime.support.MapStorage;
import be.imgn.script.internal.runtime.support.Storage;
import be.imgn.script.internal.runtime.support.Subscription;
import be.imgn.script.internal.semantics.FunctionType;
import be.imgn.script.internal.semantics.SubscriptionType;
import be.imgn.script.internal.semantics.Type;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.CRC32C;
import org.jspecify.annotations.Nullable;

/// Writes the save of a VM (milestone 7 design 4, 5): two passes over its state, both with explicit work lists.
/// The first walks the roots in the order of design 4.7 (module variables, saved host variables, registry
/// lists), numbering the types, functions, Java objects, codecs and enum classes the data needs as it first
/// needs them, and the counted objects and subscriptions in post-order; the events the registry lists use are
/// then numbered in the engine's declaration order. The second writes the sections in order into one buffer,
/// running the codecs in the order of the Java table, and ends with the CRC32C of every byte before it.
///
/// The order of everything written follows from the VM's state alone (D1): modules by position, variables by
/// declaration, host variables and host arrays by name, registry lists by event, subscriptions in dispatch
/// order, elements by index, map entries in insertion order, everything else by the walk's first meeting.
/// Identity maps only answer whether an object was met before; nothing iterates a hash structure.
public final class SaveWriter {

    private final VmStateView view;
    private final Layouts layouts = new Layouts();
    private final SaveSchema schema;
    private final JavaTable javaTable;
    private final ObjectContents contents;
    private final ObjectGraph graph;
    private final @Nullable IdentityTable identities;

    /// Whether the walk also checks the host variables a save leaves out ([#firstNull(VmStateView)]).
    private final boolean everyHostVariable;

    private final List<SaveRoot> roots = new ArrayList<>();
    private final List<RegistryList> registryLists = new ArrayList<>();

    /// Each installed module's position, by name. Looked up only, never iterated.
    private final Map<String, Integer> modulePositions = new HashMap<>();

    private SaveWriter(VmStateView view, @Nullable IdentityTable identities, boolean everyHostVariable) {
        this.view = view;
        this.identities = identities;
        this.everyHostVariable = everyHostVariable;
        this.schema = new SaveSchema(new FunctionDirectory(view));
        this.javaTable = new JavaTable(view, schema, identities);
        this.contents = new ObjectContents(view, schema, layouts);
        this.graph = new ObjectGraph(contents, schema, javaTable);
    }

    /// Returns the save of the VM `view` shows, between calls.
    ///
    /// @throws IllegalStateException if a Java object has no codec or a codec throws (W1), naming its path, or
    ///     VM state breaks an invariant only a runtime bug breaks
    public static byte[] write(VmStateView view) {
        return write(view, null);
    }

    /// Returns the save of the VM `view` shows, between calls, as [#write(VmStateView)] does; with `identities`,
    /// a reload's identity table, in identity mode (plan refinement 9): every Java object, and every active
    /// subscription, is written as its index in the table, which the bytes then need to be read.
    ///
    /// @throws IllegalStateException as [#write(VmStateView)] does
    public static byte[] write(VmStateView view, @Nullable IdentityTable identities) {
        var writer = new SaveWriter(view, identities, false);
        writer.walk();
        return writer.encode();
    }

    /// Returns where the state `view` shows holds `null` where its type allows none, the first the writer's
    /// first pass meets; `null` if it holds none (milestone 7 design 5.13.9, plan amendment 135): what a restore
    /// and a reload check once their new initialisers ran, one of which may have read a variable before its
    /// initialiser ran. The walk is a save's first pass, in work linear in the state, charged as a save's: over
    /// the roots a save walks, and the writable host variables it leaves out, which hold Java objects; Java
    /// objects and subscriptions are passed by identity, so that no codec runs and no object without one fails
    /// it.
    public static @Nullable String firstNull(VmStateView view) {
        var writer = new SaveWriter(view, new IdentityTable(), true);
        try {
            writer.walk();
            return null;
        } catch (UnexpectedNullException exception) {
            return exception.path();
        }
    }

    private void walk() {
        var modules = view.modules();
        for (var position = 0; position < modules.size(); position++) {
            var module = modules.get(position);
            modulePositions.put(module.name(), position);
            for (var variable : module.schema().variables()) {
                schema.typeIndex(variable.type());
                var cells = new ArrayList<Object>();
                for (var cellName : variable.cellNames()) {
                    cells.add(module.cells().apply(cellName));
                }
                var path = module.name() + "." + variable.name();
                walkRoot(rootOf(variable.type(), cells, path));
            }
        }
        for (var host : view.hostVariables()) {
            schema.typeIndex(host.type());
            if (host.saved() || everyHostVariable) {
                walkRoot(rootOf(host.type(), host.cells(), "global " + host.path()));
            }
        }
        var usedEvents = new ArrayList<VmStateView.RegistryState>();
        for (var registry : view.registries()) {
            var listed = new ArrayList<Subscription>();
            SaveWork.charge(registry.entries().size());
            for (var entry : registry.entries()) {
                if (entry.isSubscribed() && !entry.isCancelled()) {
                    graph.walkRegistryEntry(entry, "events." + registry.path() + "[" + listed.size() + "]");
                    listed.add(entry);
                }
            }
            if (!listed.isEmpty()) {
                usedEvents.add(registry);
                registryLists.add(new RegistryList(registry.path(), listed));
            }
        }
        schema.numberEvents(usedEvents);
    }

    private SaveRoot rootOf(Type type, List<Object> cells, String path) {
        var field = SequenceWalker.Field.whole(type, layouts.layoutOf(type).scalarCount());
        return new SaveRoot(List.of(field), new CellScalars(cells), _ -> path);
    }

    private void walkRoot(SaveRoot root) {
        roots.add(root);
        graph.walkRoot(root);
    }

    private byte[] encode() {
        var file = new SaveOutput();
        var sections = encodeSections(file);
        var magic = SaveFormat.magic();
        // The sections are encoded first, in file order, and copied once into a file of their total size.
        file.reserve(magic.length + Integer.BYTES + SaveOutput.sizeOfSections(sections) + Integer.BYTES);
        file.writeBytes(magic, 0, magic.length);
        file.writeInt(SaveFormat.VERSION);
        for (var section : sections) {
            file.writeSection(section);
        }
        var crc = new CRC32C();
        file.updateChecksum(crc);
        file.writeInt((int) crc.getValue());
        return file.toByteArray();
    }

    /// Encodes the sections of `file`, in file order, which numbers the strings in that order.
    private List<SaveOutput.Section> encodeSections(SaveOutput file) {
        var sections = new ArrayList<SaveOutput.Section>();
        var section = file.section();
        schema.write(section);
        schema.seal();
        sections.add(new SaveOutput.Section(SaveFormat.SECTION_SCHEMA, section));
        section = file.section();
        writeModules(section);
        sections.add(new SaveOutput.Section(SaveFormat.SECTION_MODULES, section));
        section = file.section();
        writeHostVariables(section);
        sections.add(new SaveOutput.Section(SaveFormat.SECTION_HOST, section));
        section = file.section();
        javaTable.write(section);
        sections.add(new SaveOutput.Section(SaveFormat.SECTION_JAVA, section));
        section = file.section();
        writeObjects(section);
        sections.add(new SaveOutput.Section(SaveFormat.SECTION_OBJECTS, section));
        section = file.section();
        writeRoots(section);
        sections.add(new SaveOutput.Section(SaveFormat.SECTION_ROOTS, section));
        section = file.section();
        section.writeLong(view.generatorState());
        sections.add(new SaveOutput.Section(SaveFormat.SECTION_GENERATOR, section));
        section = file.section();
        writeHostArrays(section);
        sections.add(new SaveOutput.Section(SaveFormat.SECTION_HOST_ARRAYS, section));
        section = file.section();
        section.writeCount(0);
        sections.add(new SaveOutput.Section(SaveFormat.SECTION_COROUTINES, section));
        return sections;
    }

    private void writeModules(SaveOutput output) {
        var modules = view.modules();
        output.writeCount(modules.size());
        for (var module : modules) {
            output.writeString(module.name());
            var variables = module.schema().variables();
            output.writeCount(variables.size());
            for (var variable : variables) {
                output.writeString(variable.name());
                output.writeBoolean(variable.mutable());
                output.writeCount(schema.typeIndex(variable.type()));
            }
        }
    }

    private void writeHostVariables(SaveOutput output) {
        var hosts = view.hostVariables();
        output.writeCount(hosts.size());
        for (var host : hosts) {
            output.writeString(host.path());
            output.writeCount(schema.typeIndex(host.type()));
            output.writeBoolean(host.saved());
        }
    }

    private void writeObjects(SaveOutput output) {
        var objects = graph.objects();
        output.writeCount(objects.size());
        var encoder = new ValueEncoder(output, schema, javaTable, graph);
        SaveWork.charge(objects.size());
        for (var object : objects) {
            switch (object.object()) {
                case ColumnStorage list -> writeStorage(output, object, list, SaveFormat.OBJECT_LIST, list.length());
                case MapStorage map -> writeStorage(output, object, map, SaveFormat.OBJECT_MAP, map.length());
                case FunctionValue value -> {
                    output.writeByte(SaveFormat.OBJECT_FUNCTION);
                    var type = (FunctionType) object.type();
                    output.writeCount(schema.functionIndex(value.slot(), type));
                }
                case Subscription subscription -> writeSubscription(output, subscription);
                default ->
                    throw new IllegalStateException(
                            "cannot save: an object of " + object.object().getClass());
            }
            contents.walk(object, encoder);
            writeIdentity(output, object.object());
        }
    }

    /// Writes the index of `object` in the identity table if it is an active subscription a reload keeps by
    /// identity: after its handler (plan refinement 9).
    private void writeIdentity(SaveOutput output, Object object) {
        if (identities != null && object instanceof Subscription subscription && !subscription.isCancelled()) {
            output.writeCount(identities.indexOf(subscription));
        }
    }

    private void writeStorage(SaveOutput output, WalkedObject object, Storage storage, int kind, int length) {
        output.writeByte(kind);
        output.writeCount(schema.typeIndex(object.type()));
        output.writeBoolean(storage.isImmortal());
        output.writeCount(length);
    }

    private void writeSubscription(SaveOutput output, Subscription subscription) {
        output.writeByte(SaveFormat.OBJECT_SUBSCRIPTION);
        if (subscription.isCancelled()) {
            output.writeByte(SaveFormat.SUBSCRIPTION_CANCELLED);
        } else {
            output.writeByte(
                    identities == null ? SaveFormat.SUBSCRIPTION_ACTIVE : SaveFormat.SUBSCRIPTION_KEPT_BY_IDENTITY);
        }
        if (!subscription.isCancelled()) {
            output.writeCount(schema.eventIndex(subscription.eventPath()));
            output.writeCount(positionOf(subscription.owner()));
        }
    }

    private int positionOf(String moduleName) {
        var position = modulePositions.get(moduleName);
        if (position == null) {
            throw new IllegalStateException(
                    "cannot save: a subscription of module '" + moduleName + "', which is not installed");
        }
        return position;
    }

    private void writeRoots(SaveOutput output) {
        var encoder = new ValueEncoder(output, schema, javaTable, graph);
        for (var root : roots) {
            contents.walker().walk(root.fields(), root.source(), root.entries(), root.holder(), encoder);
        }
        output.writeCount(registryLists.size());
        for (var list : registryLists) {
            output.writeCount(schema.eventIndex(list.path()));
            output.writeCount(list.subscriptions().size());
            SaveWork.charge(list.subscriptions().size());
            for (var subscription : list.subscriptions()) {
                var walked = graph.find(subscription, SubscriptionType.SUBSCRIPTION);
                if (walked == null) {
                    throw new IllegalStateException("cannot save: a subscription was not met by the walk");
                }
                output.writeCount(walked.index());
            }
        }
    }

    private void writeHostArrays(SaveOutput output) {
        var hostArrays = view.savedHostArrays();
        output.writeCount(hostArrays.size());
        for (var hostArray : hostArrays) {
            output.writeString(hostArray.name());
            var storage = hostArray.storage();
            var length = storage.length();
            output.writeCount(length);
            var columns = hostArray.columns();
            output.writeCount(columns.size());
            var source = new StorageScalars(storage, ColumnLayout.of(hostArray.elementType(), layouts));
            for (var slot = 0; slot < columns.size(); slot++) {
                var column = columns.get(slot);
                output.writeString(column.name());
                writeHostColumn(output, column.arrayClass(), source, slot, length);
            }
        }
    }

    private static void writeHostColumn(
            SaveOutput output, Class<?> arrayClass, ScalarSource source, int slot, int length) {
        SaveWork.charge(length);
        if (arrayClass == int[].class) {
            output.writeByte(SaveFormat.TYPE_I32);
            for (var entry = 0; entry < length; entry++) {
                output.writeInt(source.intAt(slot, entry));
            }
        } else if (arrayClass == float[].class) {
            output.writeByte(SaveFormat.TYPE_F32);
            for (var entry = 0; entry < length; entry++) {
                output.writeFloat(source.floatAt(slot, entry));
            }
        } else {
            output.writeByte(SaveFormat.TYPE_BOOL);
            for (var entry = 0; entry < length; entry++) {
                output.writeBoolean(source.boolAt(slot, entry));
            }
        }
    }

    /// The active subscriptions of one event that a registry list holds, in dispatch order.
    private record RegistryList(String path, List<Subscription> subscriptions) {}
}
