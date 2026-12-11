package be.imgn.script.internal.runtime;

import be.imgn.script.internal.runtime.support.ColumnShape;
import be.imgn.script.internal.runtime.support.MapStorage;
import be.imgn.script.internal.runtime.support.Storage;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import org.jspecify.annotations.Nullable;

/// The count of the counted references to the storages of a VM (milestone 5 design 2.3): a walk from the roots, with
/// an explicit work list, that finds every storage reachable from them, arrays, lists and maps alike, and the
/// references to each.
///
/// [#count(List)] only counts, writing nothing: the test oracle (`VmInvariants`) compares it with the counters.
/// [#recount(List)] applies it, as the host entries do when an `Error` left the counts too high, and as M7's loader
/// will: each reachable mortal storage's `holders` becomes the references found, its `pins` the permanent pins of
/// its roots (1 for a host array's storage, 0 for any other), its `lends` 0, and its entries beyond its published
/// ones neutral; immortal storages are left as they are (R7). Only the published, live
/// entries of a storage are references: an element or a map entry written but not yet published is not one, nor is
/// a removed map entry.
///
/// Runtime code, not on the allowlist: generated code never calls it.
public final class VmCounts {

    /// The largest value of a tag, read from a `byte` column with its sign masked.
    private static final int TAG_MASK = 0xFF;

    private VmCounts() {}

    /// Returns each storage reachable from `roots`, in the order the walk first finds them, with the number of
    /// counted references to it and the path by which it was first found. Changes nothing.
    public static List<CountedStorage> count(List<Root> roots) {
        var found = new LinkedHashMap<Storage, CountedStorage>();
        var pending = new ArrayDeque<CountedStorage>();
        for (var root : roots) {
            if (root.value() instanceof Storage storage) {
                note(found, pending, storage, root.name()).addPermanentPins(root.permanentPins());
            }
        }
        while (!pending.isEmpty()) {
            var holder = pending.remove();
            var storage = holder.storage();
            var shape = storage.shape();
            for (var index = 0; index < shape.collectionColumnCount(); index++) {
                var column = storage.referenceColumn(shape.collectionColumn(index));
                for (var entry = 0; entry < storage.entryCount(); entry++) {
                    if (storage.isLive(entry) && column[entry] instanceof Storage held) {
                        note(found, pending, held, new Path(holder, entry));
                    }
                }
            }
        }
        return List.copyOf(found.values());
    }

    /// Counts one reference to `storage`, found through `path`, and returns its count; a storage found for the first
    /// time joins `pending`.
    private static CountedStorage note(
            Map<Storage, CountedStorage> found, Queue<CountedStorage> pending, Storage storage, Object path) {
        var counted = found.get(storage);
        if (counted == null) {
            counted = new CountedStorage(storage, path);
            found.put(storage, counted);
            pending.add(counted);
        }
        counted.addReference();
        return counted;
    }

    /// Sets the counters of every mortal storage reachable from `roots` to the counted references found, with the
    /// permanent pins of their roots and no loan, and makes its entries beyond its published ones neutral.
    public static void recount(List<Root> roots) {
        for (var counted : count(roots)) {
            var storage = counted.storage();
            if (!storage.isImmortal()) {
                storage.resetCounts(counted.references(), counted.permanentPins());
                storage.neutraliseBeyondLength();
            }
        }
    }

    /// Returns the text of the key of entry `entry` of `map`, as a path names it: its one scalar, or its scalars in
    /// parentheses, in layout order, a string quoted.
    static String keyText(MapStorage map, int entry) {
        var codes = map.shape().keyCodes();
        // Looked up only, never iterated: the number of the next column of each kind.
        var numbers = new HashMap<Character, Integer>();
        var scalars = new ArrayList<String>();
        for (var position = 0; position < codes.length(); position++) {
            var code = codes.charAt(position);
            var number = numbers.merge(codeKind(code), 1, Integer::sum) - 1;
            scalars.add(scalarText(map, code, number, entry));
        }
        return scalars.size() == 1 ? scalars.getFirst() : "(" + String.join(", ", scalars) + ")";
    }

    /// Returns the kind a column code numbers its columns within: the reference kind for every reference code.
    private static char codeKind(char code) {
        return code == ColumnShape.COLUMN_STORAGE_CODE || code == ColumnShape.MAP_STORAGE_CODE
                ? ColumnShape.REFERENCE_CODE
                : code;
    }

    private static String scalarText(MapStorage map, char code, int number, int entry) {
        return switch (code) {
            case ColumnShape.TAG_CODE -> String.valueOf(map.tagColumn(number)[entry] & TAG_MASK);
            case ColumnShape.BOOL_CODE -> String.valueOf(map.boolColumn(number)[entry]);
            case ColumnShape.INT_CODE -> String.valueOf(map.intColumn(number)[entry]);
            case ColumnShape.FLOAT_CODE -> String.valueOf(map.floatColumn(number)[entry]);
            default -> referenceText(map.referenceColumn(number)[entry]);
        };
    }

    private static String referenceText(@Nullable Object value) {
        return value instanceof String text ? "\"" + text + "\"" : String.valueOf(value);
    }

    /// A counted reference outside any storage (design 2.3): a module variable's cell, per collection scalar, or the
    /// VM's reference to a host array's storage, which also holds its permanent pin.
    ///
    /// @param name the root's name in a storage's path: the module and the variable, `game.enemies`, or the host
    ///     array's path
    /// @param value what the reference holds: a storage, or anything else, which the count ignores
    /// @param permanentPins the pins the root holds on its storage: 1 for a host array, 0 otherwise
    public record Root(String name, @Nullable Object value, int permanentPins) {

        /// Creates a root that holds no pin.
        public Root(String name, @Nullable Object value) {
            this(name, value, 0);
        }
    }

    /// A storage reachable from the roots, and the counted references found to it.
    public static final class CountedStorage {

        private final Storage storage;

        /// The root's name, or the [Path] through the storage that holds it.
        private final Object firstPath;

        private int references;

        private int permanentPins;

        private CountedStorage(Storage storage, Object firstPath) {
            this.storage = storage;
            this.firstPath = firstPath;
        }

        public Storage storage() {
            return storage;
        }

        /// Returns the number of counted references to the storage: its roots and its entries in reachable storages.
        public int references() {
            return references;
        }

        private void addReference() {
            references++;
        }

        /// Returns the pins its roots hold on the storage permanently: 1 for a host array's storage (design 2.3).
        public int permanentPins() {
            return permanentPins;
        }

        private void addPermanentPins(int pins) {
            permanentPins += pins;
        }

        /// Returns the path by which the walk first found the storage: its root's name, then each element on the
        /// way by its index and each map entry by its key, `game.grid[3][0]`, `game.groups["a"][2]`; a storage
        /// whose element has several collection fields is not told apart by field.
        public String path() {
            var steps = new ArrayList<String>();
            var current = firstPath;
            while (current instanceof Path(var holder, var entry)) {
                steps.add(holder.storage() instanceof MapStorage map ? keyText(map, entry) : String.valueOf(entry));
                current = holder.firstPath;
            }
            var path = new StringBuilder(current.toString());
            for (var index = steps.size() - 1; index >= 0; index--) {
                path.append('[').append(steps.get(index)).append(']');
            }
            return path.toString();
        }
    }

    /// The entry `entry` of the storage `holder`, through which a storage was first found.
    private record Path(CountedStorage holder, int entry) {}
}
