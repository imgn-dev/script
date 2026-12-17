package be.imgn.script.internal.save.evolution;

import be.imgn.script.internal.save.BoundedText;
import be.imgn.script.internal.save.SaveFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.IntPredicate;
import org.jspecify.annotations.Nullable;

/// The walk of a save's values from its kept roots, in the writer's order (milestone 7 design 5.1): the roots in
/// file order, and from each, depth first, the objects its values refer to, each entered when first met. It finds
/// what the state that is restored holds (objects, Java values and functions reachable from roots no resolution
/// dropped) and where each is first held, which names it in mismatches (W2). Explicit work list; linear in the
/// references. A path is built only when a mismatch names it, from the objects' links to their holders, and its
/// cost is bounded: at most [#PATH_LEVELS] objects and [BoundedText#MESSAGE_LENGTH] characters.
final class ValueWalk {

    /// The most objects a path names between its root and its value: the nearest the value; `…` replaces the
    /// others.
    static final int PATH_LEVELS = 16;

    /// The most characters of a map key's text in a path (plan refinement 14).
    private static final int KEY_TEXT_LENGTH = 40;

    private static final String ELIDED = "…";

    private static final int NOT_MET = -1;
    private static final int TAG_MASK = 0xFF;

    private final SaveSkeleton skeleton;

    /// For each object, Java entry and function entry, the holder of its first reference (an object's index, or
    /// a root's index plus the object count) and that reference's position; [#NOT_MET] if none was met.
    private final int[] objectHolder;

    private final int[] objectReference;

    /// For each object the walk met, the root its first holders lead to, as a holder index.
    private final int[] objectRoot;
    private final int[] javaHolder;
    private final int[] javaReference;
    private final int[] functionHolder;
    private final int[] functionReference;

    /// The function entries, in the order the walk first met them.
    private final List<Integer> functionOrder = new ArrayList<>();

    private ValueWalk(SaveSkeleton skeleton) {
        this.skeleton = skeleton;
        var objects = skeleton.objects().size();
        objectHolder = notMet(objects);
        objectReference = notMet(objects);
        objectRoot = notMet(objects);
        javaHolder = notMet(skeleton.javaEntries().size());
        javaReference = notMet(skeleton.javaEntries().size());
        functionHolder = notMet(skeleton.schema().functions().size());
        functionReference = notMet(skeleton.schema().functions().size());
    }

    private static int[] notMet(int count) {
        var array = new int[count];
        Arrays.fill(array, NOT_MET);
        return array;
    }

    /// Walks `skeleton` from each root `keptRoot` accepts, into each object `opens` accepts.
    static ValueWalk of(SaveSkeleton skeleton, IntPredicate keptRoot, IntPredicate opens) {
        var walk = new ValueWalk(skeleton);
        for (var root = 0; root < skeleton.roots().size(); root++) {
            if (keptRoot.test(root)) {
                walk.walkFrom(skeleton.objects().size() + root, opens);
            }
        }
        return walk;
    }

    private void walkFrom(int rootHolder, IntPredicate opens) {
        var pending = new ArrayDeque<int[]>();
        pending.push(new int[] {rootHolder, 0});
        while (!pending.isEmpty()) {
            var top = pending.peek();
            var references = referencesOf(top[0]);
            if (top[1] >= references.size()) {
                pending.pop();
                continue;
            }
            var reference = top[1];
            top[1]++;
            var entered = meet(top[0], references, reference);
            if (entered != NOT_MET && opens.test(entered)) {
                pending.push(new int[] {entered, 0});
            }
        }
    }

    /// Notes the reference `reference` of `holder`, and returns the object it enters for the first time, or
    /// [#NOT_MET].
    private int meet(int holder, References references, int reference) {
        var target = references.target(reference);
        switch (references.kind(reference)) {
            case References.JAVA -> note(javaHolder, javaReference, target, holder, reference);
            case References.FUNCTION -> noteFunction(target, holder, reference);
            case References.COROUTINE -> {
                // A coroutine is a root of its own: its values are walked from its entry.
            }
            default -> {
                if (objectHolder[target] == NOT_MET) {
                    note(objectHolder, objectReference, target, holder, reference);
                    objectRoot[target] = holder >= objectRoot.length ? holder : objectRoot[holder];
                    var object = skeleton.objects().get(target);
                    if (object.kind() == SaveFormat.OBJECT_FUNCTION) {
                        noteFunction(object.function(), holder, reference);
                    }
                    return target;
                }
            }
        }
        return NOT_MET;
    }

    private void noteFunction(int function, int holder, int reference) {
        if (functionHolder[function] == NOT_MET) {
            functionOrder.add(function);
        }
        note(functionHolder, functionReference, function, holder, reference);
    }

    private static void note(int[] holders, int[] references, int target, int holder, int reference) {
        if (holders[target] == NOT_MET) {
            holders[target] = holder;
            references[target] = reference;
        }
    }

    private References referencesOf(int holder) {
        var objects = skeleton.objects().size();
        return holder < objects
                ? skeleton.objects().get(holder).references()
                : skeleton.roots().get(holder - objects).references();
    }

    /// Returns whether the walk met the object `object`.
    boolean reaches(int object) {
        return objectHolder[object] != NOT_MET;
    }

    /// Returns whether the walk met the Java entry `entry`.
    boolean reachesJava(int entry) {
        return javaHolder[entry] != NOT_MET;
    }

    /// Returns the function entries the walk met, in the order it first met them.
    List<Integer> functionOrder() {
        return functionOrder;
    }

    /// Returns the path where the object `object`, which the walk met, is first held.
    String objectPath(int object) {
        return referencePath(objectHolder[object], objectReference[object]);
    }

    /// Returns the path where the Java entry `entry`, which the walk met, is first held.
    String javaPath(int entry) {
        return referencePath(javaHolder[entry], javaReference[entry]);
    }

    /// Returns the path where a value of the function entry `function`, which the walk met, is first held.
    String functionPath(int function) {
        return referencePath(functionHolder[function], functionReference[function]);
    }

    /// Returns the path of the value of entry `entry` of the holder `holder` (an object's index, or a root's
    /// index plus the object count), followed by the steps up to `step` inside it.
    String path(int holder, int entry, @Nullable PathStep step) {
        var path = new BoundedText(BoundedText.MESSAGE_LENGTH);
        appendHolderPath(path, holder, entry);
        PathStep.appendSteps(path, step);
        return path.toString();
    }

    private String referencePath(int holder, int reference) {
        var references = referencesOf(holder);
        return path(holder, references.entry(reference), references.step(reference));
    }

    /// Appends the path of the value of entry `entry` of `holder`: its root's path, then, from the outermost
    /// object, how each object holds the next. Only the [#PATH_LEVELS] objects nearest the value are named, the
    /// others replaced by `…`, so that the cost of a path is bounded however deep its value is.
    private void appendHolderPath(BoundedText path, int holder, int entry) {
        var objects = skeleton.objects().size();
        if (holder >= objects) {
            appendRootPath(path, skeleton.roots().get(holder - objects));
            return;
        }
        if (objectHolder[holder] == NOT_MET) {
            path.append("<unreachable>");
            return;
        }
        var chain = new ArrayList<Integer>();
        var current = holder;
        while (current < objects && chain.size() < PATH_LEVELS) {
            chain.add(current);
            current = objectHolder[current];
        }
        appendRootPath(path, skeleton.roots().get(objectRoot[holder] - objects));
        if (current < objects) {
            path.append(ELIDED);
        }
        for (var index = chain.size() - 1; index >= 0; index--) {
            var held = chain.get(index);
            var parent = objectHolder[held];
            var parentReferences = referencesOf(parent);
            var reference = objectReference[held];
            appendEntry(path, parent, parentReferences.entry(reference));
            PathStep.appendSteps(path, parentReferences.step(reference));
        }
        appendEntry(path, holder, entry);
    }

    /// Appends how a path names the value of entry `entry` of `holder` after the holder's own path: `[3]` for an
    /// element, `["key"]` for a map's value, nothing for a root, a function value's captures or a subscription.
    private void appendEntry(BoundedText path, int holder, int entry) {
        if (holder >= skeleton.objects().size()) {
            return;
        }
        var object = skeleton.objects().get(holder);
        switch (object.kind()) {
            case SaveFormat.OBJECT_LIST -> path.append('[').append(entry).append(']');
            case SaveFormat.OBJECT_MAP ->
                path.append('[').append(keyText(object, entry)).append(']');
            default -> {
                // Named by the steps that follow.
            }
        }
    }

    private void appendRootPath(BoundedText path, SaveSkeleton.Root root) {
        switch (root.kind()) {
            case SaveSkeleton.Root.MODULE_VARIABLE -> {
                var module = skeleton.modules().get(root.owner());
                path.append(module.name())
                        .append('.')
                        .append(module.variables().get(root.position()).name());
            }
            case SaveSkeleton.Root.HOST_VARIABLE ->
                path.append("global ")
                        .append(skeleton.hostVariables().get(root.owner()).path());
            case SaveSkeleton.Root.COROUTINE_VARIABLE, SaveSkeleton.Root.COROUTINE_RESULT -> {
                var function = skeleton.coroutines().get(root.owner()).function();
                var entry = skeleton.schema().functions().get(function);
                path.append("coroutine ")
                        .append(entry.module())
                        .append('.')
                        .append(entry.name())
                        .append('#')
                        .append(root.owner())
                        .append('.');
                var coroutine = entry.coroutine();
                if (root.kind() == SaveSkeleton.Root.COROUTINE_RESULT || coroutine == null) {
                    path.append("result");
                } else {
                    path.append(coroutine.variables().get(root.position()).name());
                }
            }
            default ->
                path.append("events.")
                        .append(skeleton.schema().events().get(root.owner()).path())
                        .append('[')
                        .append(root.position())
                        .append(']');
        }
    }

    /// Returns the text of the saved key of entry `entry` of `map`: its scalars in their logical order, one
    /// alone or several in parentheses, cut at 40 characters. The map's [KeyIndex] lists the columns that hold
    /// the entry, so the text costs the scalars it shows, whatever the number of the map's key columns.
    static String keyText(SaveSkeleton.SavedObject map, int entry) {
        var text = new BoundedText(KEY_TEXT_LENGTH);
        var index = map.keyIndex();
        var count = index.columnCount(entry);
        var several = count > 1;
        if (several) {
            text.append('(');
        }
        for (var ordinal = 0; ordinal < count && !text.isFull(); ordinal++) {
            if (ordinal > 0) {
                text.append(", ");
            }
            appendScalar(text, map.keyColumns().get(index.column(entry, ordinal)), index.position(entry, ordinal));
        }
        if (several) {
            text.append(')');
        }
        return text.toString();
    }

    private static void appendScalar(BoundedText text, SaveSkeleton.KeyColumn column, int index) {
        switch (column.values()) {
            case byte[] tags -> text.append(tags[index] & TAG_MASK);
            case int[] ints -> text.append(ints[index]);
            case long[] longs -> text.append(Long.toString(longs[index]));
            case float[] floats -> text.append(Float.toString(floats[index]));
            case boolean[] bools -> text.append(Boolean.toString(bools[index]));
            case String[] strings -> {
                var string = strings[index];
                if (string == null) {
                    text.append("null");
                } else {
                    text.append('"').append(string).append('"');
                }
            }
            default -> text.append('?');
        }
    }
}
