package be.imgn.script.internal.save;

import static java.util.Objects.requireNonNull;

import be.imgn.script.internal.runtime.support.CoroutineHandle;
import be.imgn.script.internal.runtime.support.FunctionValue;
import be.imgn.script.internal.runtime.support.Storage;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.CollectionType;
import be.imgn.script.internal.semantics.CoroutineType;
import be.imgn.script.internal.semantics.FunctionType;
import be.imgn.script.internal.semantics.JavaClassType;
import be.imgn.script.internal.semantics.NullableType;
import be.imgn.script.internal.semantics.OpaqueType;
import be.imgn.script.internal.semantics.SubscriptionType;
import be.imgn.script.internal.semantics.Type;
import org.jspecify.annotations.Nullable;

/// The sink of the writer's second pass (milestone 7 design 4.2, 4.3): writes each tag column, each struct
/// without fields and each leaf column in the encoding of its type, references as the indices the first pass
/// gave.
final class ValueEncoder implements SequenceSink {

    private final SaveOutput output;
    private final SaveSchema schema;
    private final JavaTable javaTable;
    private final ObjectGraph objects;
    private final CoroutineTable coroutines;

    /// Creates the encoder writing into `output`, the objects being those the walk `objects` met and the coroutines
    /// those of `coroutines`.
    ValueEncoder(
            SaveOutput output, SaveSchema schema, JavaTable javaTable, ObjectGraph objects, CoroutineTable coroutines) {
        this.output = output;
        this.schema = schema;
        this.javaTable = javaTable;
        this.objects = objects;
        this.coroutines = coroutines;
    }

    /// Returns the exception of a `null` where the type has none, which only a runtime bug causes.
    static IllegalStateException unexpectedNull(String path) {
        return new UnexpectedNullException(path);
    }

    @Override
    public void tags(int[] tags) {
        for (var tag : tags) {
            output.writeByte(tag);
        }
    }

    @Override
    public void fieldlessStruct(int count) {
        for (var index = 0; index < count; index++) {
            output.writeByte(0);
        }
    }

    @Override
    public void leaf(Type type, ScalarSource source, int slot, int[] entries, LeafPath path) {
        switch (type) {
            case BuiltinType.I32, BuiltinType.I64, BuiltinType.F32, BuiltinType.BOOL ->
                writeScalars(type, source, slot, entries);
            case BuiltinType.STRING -> writeStrings(source, slot, entries, path, false);
            case NullableType(var base)
            when base == BuiltinType.STRING -> writeStrings(source, slot, entries, path, true);
            case JavaClassType _, OpaqueType _, NullableType _ -> writeJavaObjects(source, slot, entries);
            case CollectionType _ -> writeStorages(type, source, slot, entries);
            case FunctionType function -> writeFunctions(function, source, slot, entries);
            case SubscriptionType _ -> writeSubscriptions(source, slot, entries);
            case CoroutineType _ -> writeCoroutines(source, slot, entries);
            default -> throw new IllegalStateException("cannot save: a value of type " + type.displayName());
        }
    }

    private void writeScalars(Type type, ScalarSource source, int slot, int[] entries) {
        switch (type) {
            case BuiltinType.I32 -> {
                for (var entry : entries) {
                    output.writeInt(source.intAt(slot, entry));
                }
            }
            case BuiltinType.I64 -> {
                for (var entry : entries) {
                    output.writeLong(source.longAt(slot, entry));
                }
            }
            case BuiltinType.F32 -> {
                for (var entry : entries) {
                    output.writeFloat(source.floatAt(slot, entry));
                }
            }
            default -> {
                for (var entry : entries) {
                    output.writeBoolean(source.boolAt(slot, entry));
                }
            }
        }
    }

    private void writeStrings(ScalarSource source, int slot, int[] entries, LeafPath path, boolean nullable) {
        for (var entry : entries) {
            var string = (String) source.referenceAt(slot, entry);
            if (string == null && !nullable) {
                throw unexpectedNull(path.of(entry));
            }
            output.writeString(string);
        }
    }

    private void writeJavaObjects(ScalarSource source, int slot, int[] entries) {
        for (var entry : entries) {
            var object = source.referenceAt(slot, entry);
            output.writeCount(object == null ? 0 : javaTable.indexOf(object) + 1);
        }
    }

    private void writeStorages(Type type, ScalarSource source, int slot, int[] entries) {
        for (var entry : entries) {
            var storage = (Storage) source.referenceAt(slot, entry);
            output.writeCount(storage == null || storage.isEmptyConstant() ? 0 : indexOf(storage, type) + 1);
        }
    }

    private void writeFunctions(FunctionType type, ScalarSource source, int slot, int[] entries) {
        for (var entry : entries) {
            var value = (FunctionValue) source.referenceAt(slot, entry);
            output.writeVarint(referenceTo(value, type));
        }
    }

    /// Returns the encoding of a reference of type `type` to `value` (design 4.2): an object's index, or the
    /// index of its function with the flag of an installation constant or an unavailable value.
    private int referenceTo(@Nullable FunctionValue value, FunctionType type) {
        if (value == null) {
            throw unexpectedNull(type.displayName());
        }
        var slot = value.slot();
        int number;
        int flag;
        if (slot.isRetired()) {
            number = schema.functionIndex(slot, type);
            flag = SaveFormat.REFERENCE_UNAVAILABLE;
        } else if (value.isInstallationConstant()) {
            number = schema.functionIndex(slot, type);
            flag = SaveFormat.REFERENCE_CONSTANT;
        } else {
            number = indexOf(value, type);
            flag = SaveFormat.REFERENCE_OBJECT;
        }
        return (number << SaveFormat.REFERENCE_FLAG_BITS) | flag;
    }

    private void writeCoroutines(ScalarSource source, int slot, int[] entries) {
        for (var entry : entries) {
            output.writeCount(coroutines.indexOf((CoroutineHandle) requireNonNull(source.referenceAt(slot, entry))));
        }
    }

    private void writeSubscriptions(ScalarSource source, int slot, int[] entries) {
        for (var entry : entries) {
            output.writeCount(indexOf(source.referenceAt(slot, entry), SubscriptionType.SUBSCRIPTION));
        }
    }

    private int indexOf(@Nullable Object object, Type type) {
        var walked = object == null ? null : objects.find(object, type);
        if (walked == null || walked.index() == WalkedObject.IN_PROGRESS) {
            throw new IllegalStateException("cannot save: an object was not met by the walk");
        }
        return walked.index();
    }
}
