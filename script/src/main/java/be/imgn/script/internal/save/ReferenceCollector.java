package be.imgn.script.internal.save;

import be.imgn.script.internal.runtime.support.CoroutineHandle;
import be.imgn.script.internal.runtime.support.FunctionValue;
import be.imgn.script.internal.runtime.support.Storage;
import be.imgn.script.internal.runtime.support.Subscription;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.CollectionType;
import be.imgn.script.internal.semantics.CoroutineType;
import be.imgn.script.internal.semantics.FunctionType;
import be.imgn.script.internal.semantics.JavaClassType;
import be.imgn.script.internal.semantics.NullableType;
import be.imgn.script.internal.semantics.OpaqueType;
import be.imgn.script.internal.semantics.SubscriptionType;
import be.imgn.script.internal.semantics.Type;
import java.util.ArrayList;
import java.util.List;

/// The sink of the writer's first pass (milestone 7 design 5.1): in the order of the file, notes each Java
/// object in the Java table, each function a reference names in the schema and each coroutine a handle names in
/// the table of coroutines, and collects the references to counted objects and subscriptions, which the walk then
/// visits in that order. Scalars, tags and empty constants are passed over.
final class ReferenceCollector implements SequenceSink {

    private final SaveSchema schema;
    private final JavaTable javaTable;
    private final CoroutineTable coroutines;
    private final SaveScope scope;
    private final List<Reference> references = new ArrayList<>();

    ReferenceCollector(SaveSchema schema, JavaTable javaTable, CoroutineTable coroutines, SaveScope scope) {
        this.schema = schema;
        this.javaTable = javaTable;
        this.coroutines = coroutines;
        this.scope = scope;
    }

    /// Returns the references collected, in file order.
    List<Reference> references() {
        return references;
    }

    @Override
    public void tags(int[] tags) {
        // Tags hold no reference.
    }

    @Override
    public void fieldlessStruct(int count) {
        // A struct without fields holds no reference.
    }

    @Override
    public void leaf(Type type, ScalarSource source, int slot, int[] entries, LeafPath path) {
        switch (type) {
            case JavaClassType _, OpaqueType _ -> noteJavaObjects(source, slot, entries, path, false);
            case NullableType(var base)
            when base != BuiltinType.STRING -> noteJavaObjects(source, slot, entries, path, true);
            case CollectionType _ -> collectStorages(type, source, slot, entries, path);
            case FunctionType function -> collectFunctions(function, source, slot, entries, path);
            case SubscriptionType _ -> collectObjects(type, source, slot, entries, path);
            case CoroutineType _ -> noteCoroutines(source, slot, entries, path);
            default -> {
                // A scalar holds no reference.
            }
        }
    }

    private void noteJavaObjects(ScalarSource source, int slot, int[] entries, LeafPath path, boolean nullable) {
        for (var entry : entries) {
            var object = source.referenceAt(slot, entry);
            if (object != null) {
                javaTable.note(object, path::of, entry);
            } else if (!nullable) {
                throw ValueEncoder.unexpectedNull(path.of(entry));
            }
        }
    }

    private void noteCoroutines(ScalarSource source, int slot, int[] entries, LeafPath path) {
        for (var entry : entries) {
            if (!(source.referenceAt(slot, entry) instanceof CoroutineHandle coroutine)) {
                throw ValueEncoder.unexpectedNull(path.of(entry));
            }
            scope.checkHeld(coroutine, () -> path.of(entry));
            coroutines.note(coroutine);
        }
    }

    private void collectStorages(Type type, ScalarSource source, int slot, int[] entries, LeafPath path) {
        for (var entry : entries) {
            if (!(source.referenceAt(slot, entry) instanceof Storage storage)) {
                throw ValueEncoder.unexpectedNull(path.of(entry));
            }
            if (!storage.isEmptyConstant()) {
                references.add(new Reference(storage, type, path, entry));
            }
        }
    }

    private void collectFunctions(FunctionType type, ScalarSource source, int slot, int[] entries, LeafPath path) {
        for (var entry : entries) {
            if (!(source.referenceAt(slot, entry) instanceof FunctionValue value)) {
                throw ValueEncoder.unexpectedNull(path.of(entry));
            }
            var slotOfValue = value.slot();
            if (slotOfValue.isRetired() || value.isInstallationConstant()) {
                schema.functionIndex(slotOfValue, type);
            } else {
                references.add(new Reference(value, type, path, entry));
            }
        }
    }

    private void collectObjects(Type type, ScalarSource source, int slot, int[] entries, LeafPath path) {
        for (var entry : entries) {
            var object = source.referenceAt(slot, entry);
            if (object == null) {
                throw ValueEncoder.unexpectedNull(path.of(entry));
            }
            if (object instanceof Subscription subscription) {
                scope.checkHeld(subscription, () -> path.of(entry));
            }
            references.add(new Reference(object, type, path, entry));
        }
    }

    /// A reference to a counted object or a subscription.
    ///
    /// @param object the object
    /// @param type the reference's static type
    /// @param path the path of the leaf that holds it
    /// @param entry the entry of the leaf that holds it
    record Reference(Object object, Type type, LeafPath path, int entry) {}
}
