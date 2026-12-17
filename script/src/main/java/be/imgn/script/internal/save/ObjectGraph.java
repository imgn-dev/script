package be.imgn.script.internal.save;

import be.imgn.script.internal.semantics.ArrayType;
import be.imgn.script.internal.semantics.SubscriptionType;
import be.imgn.script.internal.semantics.Type;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// The writer's first pass (milestone 7 design 5.1): the walk from the roots that finds every counted object
/// and subscription they reach, each once, and numbers them in post-order (FMT7), with an explicit work list.
///
/// Each object's sequences are walked first, in file order, which notes its Java objects and functions and
/// collects its references; then each reference not met before is walked in turn, in that order, and the object
/// gets its index once all of them have theirs. So every object refers only to objects written before it. A
/// reference to an object whose walk is in progress would be a cycle, which no VM can make (milestone 6 design
/// 3.1).
///
/// A storage that `toList` or `toArray` shares (design 2.4) may be held both as a list and as an array; it is
/// then two objects, one of each type, since a reference's type is its object's (FMT8). The storage is
/// copied on its first change either way, so a restored VM that holds two storages behaves the same (milestone 7
/// plan, amendment 54).
final class ObjectGraph {

    private final ObjectContents contents;
    private final SaveSchema schema;
    private final JavaTable javaTable;
    private final CoroutineTable coroutines;
    private final SaveScope scope;

    /// Each object met, by identity: only answers whether an object was met before, never iterated.
    private final IdentityHashMap<Object, WalkedObject> walked = new IdentityHashMap<>();

    /// Each storage met as an array, by identity, which [#walked] then holds only as a list.
    private final IdentityHashMap<Object, WalkedObject> walkedArrays = new IdentityHashMap<>();

    private final List<WalkedObject> objects = new ArrayList<>();

    ObjectGraph(
            ObjectContents contents,
            SaveSchema schema,
            JavaTable javaTable,
            CoroutineTable coroutines,
            SaveScope scope) {
        this.contents = contents;
        this.schema = schema;
        this.javaTable = javaTable;
        this.coroutines = coroutines;
        this.scope = scope;
    }

    /// Returns the objects, in index order.
    List<WalkedObject> objects() {
        return objects;
    }

    /// Returns the object met as `object` held as a value of `type`, or `null` if the walk did not meet it, for
    /// the second pass's lookups.
    @Nullable
    WalkedObject find(Object object, Type type) {
        return (type instanceof ArrayType ? walkedArrays : walked).get(object);
    }

    /// Walks the sequence of `root` and every object it reaches.
    void walkRoot(SaveRoot root) {
        var collector = new ReferenceCollector(schema, javaTable, coroutines, scope);
        contents.walker().walk(root.fields(), root.source(), root.entries(), root.holder(), collector);
        for (var reference : collector.references()) {
            visit(reference);
        }
    }

    /// Walks `subscription`, an entry of a registry list named `path`, and every object it reaches.
    void walkRegistryEntry(Object subscription, String path) {
        var origin = new LeafPath(_ -> path, null);
        visit(new ReferenceCollector.Reference(subscription, SubscriptionType.SUBSCRIPTION, origin, 0));
    }

    private void visit(ReferenceCollector.Reference reference) {
        var pending = new ArrayDeque<Frame>();
        enter(reference, pending);
        while (!pending.isEmpty()) {
            var top = pending.peek();
            if (top.next < top.references.size()) {
                var child = top.references.get(top.next);
                top.next++;
                enter(child, pending);
            } else {
                pending.pop();
                top.object.complete(objects.size());
                objects.add(top.object);
            }
        }
    }

    /// Begins the walk of the object `reference` refers to, if it was not met before: walks its sequences and
    /// pushes it with the references they hold.
    ///
    /// @throws IllegalStateException if its walk is in progress: a cycle
    private void enter(ReferenceCollector.Reference reference, Deque<Frame> pending) {
        var met = find(reference.object(), reference.type());
        if (met != null) {
            if (met.index() == WalkedObject.IN_PROGRESS) {
                throw new IllegalStateException("cannot save: VM state holds a cycle through '"
                        + reference.path().of(reference.entry()) + "'");
            }
            return;
        }
        var object = new WalkedObject(reference.object(), reference.type(), reference.path(), reference.entry());
        (reference.type() instanceof ArrayType ? walkedArrays : walked).put(reference.object(), object);
        var collector = new ReferenceCollector(schema, javaTable, coroutines, scope);
        contents.walk(object, collector);
        pending.push(new Frame(object, collector.references()));
    }

    /// An object whose walk is in progress, and the references it holds, `next` the first not walked yet.
    private static final class Frame {
        private final WalkedObject object;
        private final List<ReferenceCollector.Reference> references;
        private int next;

        Frame(WalkedObject object, List<ReferenceCollector.Reference> references) {
            this.object = object;
            this.references = references;
        }
    }
}
