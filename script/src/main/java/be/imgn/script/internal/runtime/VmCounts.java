package be.imgn.script.internal.runtime;

import be.imgn.script.internal.runtime.support.ColumnStorage;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import org.jspecify.annotations.Nullable;

/// The count of the counted references to the storages of a VM (milestone 5 design 2.3): a walk from the roots, with
/// an explicit work list, that finds every storage reachable from them and the references to each.
///
/// [#count(List)] only counts, writing nothing: the test oracle (`VmInvariants`) compares it with the counters.
/// [#recount(List)] applies it, as the host entries do when an `Error` left the counts too high, and as M7's loader
/// will: each reachable mortal storage's `holders` becomes the references found, its `pins` and `lends` 0, and its
/// entries beyond its length neutral; immortal storages are left as they are (R7). Only the first `length` entries of
/// a storage are references: an element written but not yet published is not one.
///
/// Runtime code, not on the allowlist: generated code never calls it.
public final class VmCounts {

    private VmCounts() {}

    /// Returns each storage reachable from `roots`, in the order the walk first finds them, with the number of
    /// counted references to it and the path by which it was first found. Changes nothing.
    public static List<CountedStorage> count(List<Root> roots) {
        var found = new LinkedHashMap<ColumnStorage, CountedStorage>();
        var pending = new ArrayDeque<CountedStorage>();
        for (var root : roots) {
            if (root.value() instanceof ColumnStorage storage) {
                note(found, pending, storage, root.name());
            }
        }
        while (!pending.isEmpty()) {
            var holder = pending.remove();
            var storage = holder.storage();
            var shape = storage.shape();
            for (var index = 0; index < shape.collectionColumnCount(); index++) {
                var column = storage.referenceColumn(shape.collectionColumn(index));
                for (var entry = 0; entry < storage.length(); entry++) {
                    if (column[entry] instanceof ColumnStorage held) {
                        note(found, pending, held, new Path(holder, entry));
                    }
                }
            }
        }
        return List.copyOf(found.values());
    }

    /// Counts one reference to `storage`, found through `path`; a storage found for the first time joins `pending`.
    private static void note(
            Map<ColumnStorage, CountedStorage> found,
            Queue<CountedStorage> pending,
            ColumnStorage storage,
            Object path) {
        var counted = found.get(storage);
        if (counted == null) {
            counted = new CountedStorage(storage, path);
            found.put(storage, counted);
            pending.add(counted);
        }
        counted.addReference();
    }

    /// Sets the counters of every mortal storage reachable from `roots` to the counted references found, with no pin
    /// and no loan, and makes its entries beyond its length neutral.
    public static void recount(List<Root> roots) {
        for (var counted : count(roots)) {
            var storage = counted.storage();
            if (!storage.isImmortal()) {
                storage.resetCounts(counted.references());
                storage.neutraliseBeyondLength();
            }
        }
    }

    /// A counted reference outside any storage: a module variable's cell, per collection scalar (design 2.3).
    ///
    /// @param name the root's name in a storage's path: the module and the variable, `game.enemies`
    /// @param value what the reference holds: a storage, or anything else, which the count ignores
    public record Root(String name, @Nullable Object value) {}

    /// A storage reachable from the roots, and the counted references found to it.
    public static final class CountedStorage {

        private final ColumnStorage storage;

        /// The root's name, or the [Path] through the storage that holds it.
        private final Object firstPath;

        private int references;

        private CountedStorage(ColumnStorage storage, Object firstPath) {
            this.storage = storage;
            this.firstPath = firstPath;
        }

        public ColumnStorage storage() {
            return storage;
        }

        /// Returns the number of counted references to the storage: its roots and its entries in reachable storages.
        public int references() {
            return references;
        }

        private void addReference() {
            references++;
        }

        /// Returns the path by which the walk first found the storage: its root's name, then the index of each
        /// element on the way, `game.grid[3][0]`; a storage whose element has several collection fields is
        /// not told apart by field.
        public String path() {
            var indices = new ArrayList<Integer>();
            var current = firstPath;
            while (current instanceof Path(var holder, var entry)) {
                indices.add(entry);
                current = holder.firstPath;
            }
            var path = new StringBuilder(current.toString());
            for (var index = indices.size() - 1; index >= 0; index--) {
                path.append('[').append(indices.get(index)).append(']');
            }
            return path.toString();
        }
    }

    /// The entry `entry` of the storage `holder`, through which a storage was first found.
    private record Path(CountedStorage holder, int entry) {}
}
