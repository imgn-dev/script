package be.imgn.script.internal.save;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntFunction;
import org.jspecify.annotations.Nullable;

/// The Java object table of a save (milestone 7 design 4.8): each distinct Java object the data refers to, by
/// identity (K6), in the order the writer's walk first meets it, with how it is written: by its codec (K4), or
/// as a constant of a declared enum class without one (K5).
final class JavaTable {

    /// What a class without a codec maps to in [#codecsByClass].
    private static final Object NO_CODEC = new Object();

    private final CodecTable codecs;
    private final VmStateView view;
    private final SaveSchema schema;
    private final @Nullable IdentityTable identities;
    private final List<Entry> entries = new ArrayList<>();

    /// Each object's index: only answers whether an object was met before, never iterated.
    private final IdentityHashMap<Object, Integer> indices = new IdentityHashMap<>();

    /// The codec of each class met so far, or [#NO_CODEC]. Looked up only, never iterated.
    private final Map<Class<?>, Object> codecsByClass = new HashMap<>();

    /// Creates the table of a save of the VM `view` shows; `identities`, a reload's identity table, passes every
    /// Java object by identity instead of through its codec (plan refinement 9), if it is not `null`.
    JavaTable(VmStateView view, SaveSchema schema, @Nullable IdentityTable identities) {
        this.codecs = view.codecs();
        this.view = view;
        this.schema = schema;
        this.identities = identities;
    }

    /// Notes `object`, met at the path `paths` gives for `entry`, if it is new.
    ///
    /// @throws IllegalStateException if its class has no codec and it is no constant of a declared enum class
    ///     (W1)
    void note(Object object, IntFunction<String> paths, int entry) {
        if (indices.containsKey(object)) {
            return;
        }
        var codec = identities == null ? codecOf(object.getClass()) : null;
        Entry added;
        if (identities != null) {
            added = new Entry(object, null, identities.indexOf(object), "", "");
        } else if (codec != null) {
            added = new Entry(object, codec, schema.codecIndex(codec.name()), "", paths.apply(entry));
        } else {
            var enumName = enumClassNameOf(object);
            if (enumName == null) {
                throw new IllegalStateException("cannot save: no codec for "
                        + object.getClass().getName() + " at '" + paths.apply(entry) + "'");
            }
            added = new Entry(object, null, schema.enumClassIndex(enumName), ((Enum<?>) object).name(), "");
        }
        indices.put(object, entries.size());
        entries.add(added);
    }

    private CodecTable.@Nullable Codec codecOf(Class<?> objectClass) {
        var known = codecsByClass.get(objectClass);
        if (known == null) {
            var found = codecs.codecOf(objectClass);
            known = found == null ? NO_CODEC : found;
            codecsByClass.put(objectClass, known);
        }
        return known instanceof CodecTable.Codec codec ? codec : null;
    }

    /// Returns the script name of the declared enum class of which `object` is a constant, `null` if it is
    /// none.
    private @Nullable String enumClassNameOf(Object object) {
        if (object instanceof Enum<?> constant) {
            return view.declaredScriptName(constant.getDeclaringClass());
        }
        return null;
    }

    /// Returns the index of `object`, noted before.
    int indexOf(Object object) {
        var index = indices.get(object);
        if (index == null) {
            throw new IllegalStateException("cannot save: a Java object was not met by the walk");
        }
        return index;
    }

    /// Writes the section's content: the number of entries, then each entry, its codec run now on the VM's
    /// thread.
    ///
    /// @throws IllegalStateException if a codec throws (W1)
    void write(SaveOutput output) {
        output.writeCount(entries.size());
        SaveWork.charge(entries.size());
        for (var entry : entries) {
            var codec = entry.codec();
            if (identities != null) {
                output.writeByte(SaveFormat.JAVA_IDENTITY);
                output.writeCount(entry.index());
            } else if (codec == null) {
                output.writeByte(SaveFormat.JAVA_ENUM);
                output.writeCount(entry.index());
                output.writeString(entry.constantName());
            } else {
                output.writeByte(SaveFormat.JAVA_CODEC);
                output.writeCount(entry.index());
                var block = CodecBlocks.write(codec, entry.object(), entry.path());
                output.writeCount(block.length);
                output.writeBytes(block, 0, block.length);
            }
        }
    }

    /// An entry of the table.
    ///
    /// @param object the Java object
    /// @param codec its codec, or `null` for an enum constant
    /// @param index the schema index of its codec, or of its enum class, or its index in a reload's identity table
    /// @param constantName an enum constant's name; empty for a codec's object
    /// @param path the path where the walk first met it, for a codec's message; empty for an enum constant
    private record Entry(
            Object object, CodecTable.@Nullable Codec codec, int index, String constantName, String path) {}
}
