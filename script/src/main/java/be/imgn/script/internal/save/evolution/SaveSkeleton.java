package be.imgn.script.internal.save.evolution;

import be.imgn.script.internal.save.SavedCoroutineEntry;
import be.imgn.script.internal.save.SavedHostVariable;
import be.imgn.script.internal.save.SavedModule;
import be.imgn.script.internal.save.SavedSchema;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// What the first decoding of a save keeps (milestone 7 design 9): its schema, directory and Java table, each
/// object's kind and the references its values make, each root's references, the registry lists, the host
/// arrays, the coroutines' entries, the clock and the tick, and which variants saved values select. Matching reads
/// it to know what the data uses and where each value is first held, before the second decoding builds the state.
final class SaveSkeleton {

    private final SavedSchema schema;
    private final List<SavedModule> modules;
    private final List<SavedHostVariable> hostVariables;
    private final List<JavaEntry> javaEntries;
    private final List<SavedObject> objects;
    private final List<Root> roots;
    private final List<RegistryList> registryLists;
    private final List<HostArray> hostArrays;
    private final long generator;
    private final List<SavedCoroutineEntry> coroutines;
    private final double clock;
    private final long tick;

    /// For each saved type, whether some value selects each of its variants; `null` for a type no value of a sum
    /// type selects a variant of.
    private final boolean[] @Nullable [] usedVariants;

    /// Creates the skeleton of a save of schema `schema` and directory `modules`, whose parts the other
    /// arguments are.
    SaveSkeleton(
            SavedSchema schema,
            List<SavedModule> modules,
            List<SavedHostVariable> hostVariables,
            Parts parts,
            long generator,
            Clock clock,
            boolean[] @Nullable [] usedVariants) {
        this.schema = schema;
        this.modules = modules;
        this.hostVariables = hostVariables;
        this.javaEntries = parts.javaEntries();
        this.objects = parts.objects();
        this.roots = parts.roots();
        this.registryLists = parts.registryLists();
        this.hostArrays = parts.hostArrays();
        this.generator = generator;
        this.coroutines = parts.coroutines();
        this.clock = clock.clock();
        this.tick = clock.tick();
        this.usedVariants = usedVariants;
    }

    SavedSchema schema() {
        return schema;
    }

    List<SavedModule> modules() {
        return modules;
    }

    List<SavedHostVariable> hostVariables() {
        return hostVariables;
    }

    List<JavaEntry> javaEntries() {
        return javaEntries;
    }

    List<SavedObject> objects() {
        return objects;
    }

    List<Root> roots() {
        return roots;
    }

    List<RegistryList> registryLists() {
        return registryLists;
    }

    List<HostArray> hostArrays() {
        return hostArrays;
    }

    long generator() {
        return generator;
    }

    /// Returns the entries of `COROUTINES`, in entry order.
    List<SavedCoroutineEntry> coroutines() {
        return coroutines;
    }

    /// Returns the saved clock: 0 in a version 1 save.
    double clock() {
        return clock;
    }

    /// Returns the saved tick: 0 in a version 1 save.
    long tick() {
        return tick;
    }

    /// Returns whether some saved value selects variant `variant` of the type `type`.
    boolean usesVariant(int type, int variant) {
        var used = type >= usedVariants.length ? null : usedVariants[type];
        return used != null && used[variant];
    }

    /// The scheduler's clock and tick a save holds: 0 and 0 in version 1.
    ///
    /// @param clock the clock
    /// @param tick the tick
    record Clock(double clock, long tick) {}

    /// The parts of a save collected as it is decoded, in file order.
    ///
    /// @param javaEntries the entries of its Java table
    /// @param objects its objects
    /// @param roots its roots
    /// @param registryLists its registry lists
    /// @param hostArrays its host arrays
    /// @param coroutines its coroutines' entries, without their values
    record Parts(
            List<JavaEntry> javaEntries,
            List<SavedObject> objects,
            List<Root> roots,
            List<RegistryList> registryLists,
            List<HostArray> hostArrays,
            List<SavedCoroutineEntry> coroutines) {}

    /// An entry of the Java table: a value a codec wrote, or a constant of a declared enum class.
    static final class JavaEntry {

        private final boolean codec;
        private final int table;
        private final String name;

        /// Creates an entry: one a codec wrote if `codec`, else the constant `name`; `table` the index of its
        /// codec or enum class.
        JavaEntry(boolean codec, int table, String name) {
            this.codec = codec;
            this.table = table;
            this.name = name;
        }

        boolean codec() {
            return codec;
        }

        int table() {
            return table;
        }

        String name() {
            return name;
        }
    }

    /// An object of the save: its kind, one of [be.imgn.script.internal.save.SaveFormat]'s `OBJECT_` constants; a
    /// collection's or a function value's type index; its immortal flag; an array's or a list's length or a map's
    /// entry count; a function value's function index; and whether a subscription is active, with its event and
    /// owner position. With the references its values make, and a map's key columns.
    static final class SavedObject {

        private final int kind;
        private final int type;
        private final boolean immortal;
        private final int length;
        private final int function;
        private final boolean active;
        private final int event;
        private final int owner;
        private final References references = new References();
        private final List<KeyColumn> keyColumns = new ArrayList<>();
        private @Nullable KeyIndex keyIndex;

        private SavedObject(Builder builder) {
            this.kind = builder.kind;
            this.type = builder.type;
            this.immortal = builder.immortal;
            this.length = builder.length;
            this.function = builder.function;
            this.active = builder.active;
            this.event = builder.event;
            this.owner = builder.owner;
        }

        /// Returns a collection of kind `kind` and type `type`.
        static SavedObject collection(int kind, int type, boolean immortal, int length) {
            var builder = new Builder(kind, type);
            builder.immortal = immortal;
            builder.length = length;
            return new SavedObject(builder);
        }

        /// Returns a function value of the function `function`, of type `type`.
        static SavedObject functionValue(int kind, int type, int function) {
            var builder = new Builder(kind, type);
            builder.function = function;
            return new SavedObject(builder);
        }

        /// Returns a subscription.
        static SavedObject subscription(int kind, boolean active, int event, int owner) {
            var builder = new Builder(kind, -1);
            builder.active = active;
            builder.event = event;
            builder.owner = owner;
            return new SavedObject(builder);
        }

        int kind() {
            return kind;
        }

        int type() {
            return type;
        }

        boolean immortal() {
            return immortal;
        }

        int length() {
            return length;
        }

        int function() {
            return function;
        }

        boolean active() {
            return active;
        }

        int event() {
            return event;
        }

        int owner() {
            return owner;
        }

        References references() {
            return references;
        }

        List<KeyColumn> keyColumns() {
            return keyColumns;
        }

        /// Returns the index of a map's key columns by entry, built on the first call, once its columns are read.
        KeyIndex keyIndex() {
            var known = keyIndex;
            if (known == null) {
                known = KeyIndex.of(keyColumns, length);
                keyIndex = known;
            }
            return known;
        }

        /// The parts of an object before it is made.
        private static final class Builder {

            private final int kind;
            private final int type;
            private boolean immortal;
            private int length;
            private int function;
            private boolean active;
            private int event;
            private int owner;

            Builder(int kind, int type) {
                this.kind = kind;
                this.type = type;
            }
        }
    }

    /// A column of a map's keys: the entries whose values it holds, and its values (a `byte[]` of tags, an
    /// `int[]`, a `long[]`, a `float[]`, a `boolean[]` or a `String[]`).
    static final class KeyColumn {

        private final int[] entries;
        private final Object values;

        KeyColumn(int[] entries, Object values) {
            this.entries = entries;
            this.values = values;
        }

        int[] entries() {
            return entries;
        }

        Object values() {
            return values;
        }
    }

    /// A root: a module variable's value, a saved host variable's, an active subscription of a registry list, a live
    /// frame variable of a suspended coroutine, or the result an owned child holds (milestone 10 design 6.4).
    ///
    /// @param kind [#MODULE_VARIABLE], [#HOST_VARIABLE], [#REGISTRY_ENTRY], [#COROUTINE_VARIABLE] or
    ///     [#COROUTINE_RESULT]
    /// @param owner a module's position, a host variable's index, an event's index, or a coroutine's entry
    /// @param position a variable's position in its module, an entry's position in its registry list, or a frame
    ///     variable's position among its function's; 0 otherwise
    /// @param references the references of its value
    record Root(int kind, int owner, int position, References references) {

        static final int MODULE_VARIABLE = 0;
        static final int HOST_VARIABLE = 1;
        static final int REGISTRY_ENTRY = 2;
        static final int COROUTINE_VARIABLE = 3;
        static final int COROUTINE_RESULT = 4;
    }

    /// A registry list: an event's active subscriptions, in dispatch order.
    static final class RegistryList {

        private final int event;
        private final int[] subscriptions;

        /// Creates the list of the event `event`, whose subscriptions are the objects `subscriptions`.
        RegistryList(int event, int[] subscriptions) {
            this.event = event;
            this.subscriptions = subscriptions;
        }

        int event() {
            return event;
        }

        int[] subscriptions() {
            return subscriptions;
        }
    }

    /// A saved host array.
    ///
    /// @param name its name
    /// @param length its length
    /// @param columns its columns, in file order
    record HostArray(String name, int length, List<HostColumn> columns) {}

    /// A column of a saved host array.
    ///
    /// @param name its name
    /// @param values its values: an `int[]`, a `long[]`, a `float[]` or a `boolean[]`
    record HostColumn(String name, Object values) {}
}
