package be.imgn.script.internal.save.evolution;

import java.util.Arrays;
import org.jspecify.annotations.Nullable;

/// The references a holder's values make, in file order (milestone 7 design 4.6): to an object, to an entry of
/// the Java table, to a function without an object (an installation constant or an unavailable value), or to a
/// coroutine. Each with the entry of the value that holds it and the path step from that value to the reference.
/// Kept in parallel arrays, so that a reference costs a few ints, not an object.
final class References {

    /// A reference to an object, by its index.
    static final int OBJECT = 0;

    /// A reference to an entry of the Java table, by its index.
    static final int JAVA = 1;

    /// A reference to a function entry of the schema, without an object.
    static final int FUNCTION = 2;

    /// A reference to an entry of `COROUTINES`, by its index (milestone 10 design 6.1).
    static final int COROUTINE = 3;

    private static final int FIRST_CAPACITY = 4;

    private int size;
    private int[] kinds = new int[0];
    private int[] targets = new int[0];
    private int[] entries = new int[0];
    private @Nullable PathStep[] steps = new PathStep[0];

    /// Adds a reference of `kind` to `target`, held by the value of entry `entry` at `step`.
    void add(int kind, int target, int entry, @Nullable PathStep step) {
        if (size == kinds.length) {
            var capacity = Math.max(FIRST_CAPACITY, size * 2);
            kinds = Arrays.copyOf(kinds, capacity);
            targets = Arrays.copyOf(targets, capacity);
            entries = Arrays.copyOf(entries, capacity);
            steps = Arrays.copyOf(steps, capacity);
        }
        kinds[size] = kind;
        targets[size] = target;
        entries[size] = entry;
        steps[size] = step;
        size++;
    }

    int size() {
        return size;
    }

    int kind(int reference) {
        return kinds[reference];
    }

    int target(int reference) {
        return targets[reference];
    }

    int entry(int reference) {
        return entries[reference];
    }

    @Nullable
    PathStep step(int reference) {
        return steps[reference];
    }
}
