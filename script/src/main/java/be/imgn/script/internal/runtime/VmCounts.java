package be.imgn.script.internal.runtime;

import be.imgn.script.internal.runtime.support.ColumnShape;
import be.imgn.script.internal.runtime.support.Counted;
import be.imgn.script.internal.runtime.support.FunctionValue;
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

/// The count of the counted references to the counted objects of a VM (milestone 5 design 2.3, milestone 6
/// design 3): a walk from the roots, with an explicit work list, that finds every counted object reachable from
/// them, arrays, lists, maps and function values alike, and the references to each. It descends into the
/// counted columns of storages and into the counted captures of mortal and immortal function values (a value a
/// protection made immortal keeps its captures); a scoped or popped value is in no heap object (F11), so
/// the walk does not descend into it.
///
/// [#count(List)] only counts, writing nothing: the test oracle (`VmInvariants`) compares it with the counters.
/// [#recount(List)] applies it, as the host entries do when an `Error` left the counts too high, and as a
/// restore and a reload do once they attached the state: each reachable mortal storage's `holders` becomes the
/// references found, its `pins` the permanent pins of its roots (1 for a host array's storage, 0 for any
/// other), its `lends` 0, and its entries beyond its published ones neutral; each reachable mortal function
/// value's `holders` becomes the references found; immortal objects are left as they are (R7, F3). Only the
/// published, live entries of a storage are references: an element or a map entry written but not yet published
/// is not one, nor is a removed map entry.
///
/// Runtime code, not on the allowlist: generated code never calls it.
public final class VmCounts {

    /// The largest value of a tag, read from a `byte` column with its sign masked.
    private static final int TAG_MASK = 0xFF;

    private VmCounts() {}

    /// Returns each counted object reachable from `roots`, in the order the walk first finds them, with the
    /// number of counted references to it and the path by which it was first found. Changes nothing.
    public static List<CountedObject> count(List<Root> roots) {
        var found = new LinkedHashMap<Counted, CountedObject>();
        var pending = new ArrayDeque<CountedObject>();
        for (var root : roots) {
            if (root.value() instanceof Counted counted) {
                note(found, pending, counted, root.name()).addPermanentPins(root.permanentPins());
            }
        }
        while (!pending.isEmpty()) {
            var holder = pending.remove();
            switch (holder.object()) {
                case Storage storage -> noteEntries(found, pending, holder, storage);
                case FunctionValue value -> noteCaptures(found, pending, holder, value);
            }
        }
        return List.copyOf(found.values());
    }

    /// Counts the references the live entries of the counted columns of `storage`, found as `holder`, hold.
    private static void noteEntries(
            Map<Counted, CountedObject> found, Queue<CountedObject> pending, CountedObject holder, Storage storage) {
        var shape = storage.shape();
        for (var index = 0; index < shape.countedColumnCount(); index++) {
            var column = storage.referenceColumn(shape.countedColumn(index));
            for (var entry = 0; entry < storage.entryCount(); entry++) {
                if (storage.isLive(entry) && column[entry] instanceof Counted held) {
                    note(found, pending, held, new Path(holder, entry));
                }
            }
        }
    }

    /// Counts the references the counted captures of `value`, found as `holder`, hold, unless it is scoped or
    /// popped.
    private static void noteCaptures(
            Map<Counted, CountedObject> found,
            Queue<CountedObject> pending,
            CountedObject holder,
            FunctionValue value) {
        if (value.isScoped() || value.isPopped()) {
            return;
        }
        var layout = value.slot().layout();
        for (var index = 0; index < layout.countedReferenceCount(); index++) {
            var capture = layout.countedReference(index);
            if (value.referenceCapture(capture) instanceof Counted held) {
                note(found, pending, held, new Path(holder, capture));
            }
        }
    }

    /// Counts one reference to `counted`, found through `path`, and returns its count; an object found for the
    /// first time joins `pending`.
    private static CountedObject note(
            Map<Counted, CountedObject> found, Queue<CountedObject> pending, Counted counted, Object path) {
        var object = found.get(counted);
        if (object == null) {
            object = new CountedObject(counted, path);
            found.put(counted, object);
            pending.add(object);
        }
        object.addReference();
        return object;
    }

    /// Sets the counters of every mortal storage reachable from `roots` to the counted references found, with
    /// the permanent pins of their roots and no loan, and makes its entries beyond its published ones neutral;
    /// sets the holders of every mortal function value reachable from them to the counted references found.
    public static void recount(List<Root> roots) {
        for (var found : count(roots)) {
            switch (found.object()) {
                case Storage storage
                when !storage.isImmortal() -> {
                    storage.resetCounts(found.references(), found.permanentPins());
                    storage.neutraliseBeyondLength();
                }
                case FunctionValue value when value.isMortal() -> value.resetHolders(found.references());
                default -> {
                    // Immortal objects keep their counts (R7, F3); scoped and popped values have none (F11).
                }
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
        return ColumnShape.isCountedCode(code) ? ColumnShape.REFERENCE_CODE : code;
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

    /// A counted reference outside any counted object (design 2.3): a module variable's cell, per counted
    /// scalar, or the VM's reference to a host array's storage, which also holds its permanent pin.
    ///
    /// @param name the root's name in an object's path: the module and the variable, `game.enemies`, or the
    ///     host array's path
    /// @param value what the reference holds: a counted object, or anything else, which the count ignores
    /// @param permanentPins the pins the root holds on its storage: 1 for a host array, 0 otherwise
    public record Root(String name, @Nullable Object value, int permanentPins) {

        /// Creates a root that holds no pin.
        public Root(String name, @Nullable Object value) {
            this(name, value, 0);
        }
    }

    /// A counted object reachable from the roots, and the counted references found to it.
    public static final class CountedObject {

        private final Counted object;

        /// The root's name, or the [Path] through the object that holds it.
        private final Object firstPath;

        private int references;

        private int permanentPins;

        private CountedObject(Counted object, Object firstPath) {
            this.object = object;
            this.firstPath = firstPath;
        }

        public Counted object() {
            return object;
        }

        /// Returns the number of counted references to the object: its roots, its entries in reachable storages
        /// and its captures in reachable function values.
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

        /// Returns the path by which the walk first found the object: its root's name, then each element on the
        /// way by its index, each map entry by its key and each capture by its name, `game.grid[3][0]`,
        /// `game.groups["a"][2]`, `game.handlers[0].targets`; an object whose holder has several counted fields
        /// is not told apart by field.
        public String path() {
            var steps = new ArrayList<String>();
            var current = firstPath;
            while (current instanceof Path(var holder, var entry)) {
                steps.add(stepText(holder.object(), entry));
                current = holder.firstPath;
            }
            var path = new StringBuilder(current.toString());
            for (var index = steps.size() - 1; index >= 0; index--) {
                path.append(steps.get(index));
            }
            return path.toString();
        }

        private static String stepText(Counted holder, int entry) {
            return switch (holder) {
                case MapStorage map -> "[" + keyText(map, entry) + "]";
                case Storage _ -> "[" + entry + "]";
                case FunctionValue value -> "." + value.slot().layout().referenceName(entry);
            };
        }
    }

    /// The entry `entry` of the storage `holder`, or its reference capture `entry` if it is a function value,
    /// through which an object was first found.
    private record Path(CountedObject holder, int entry) {}
}
