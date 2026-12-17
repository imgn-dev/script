package be.imgn.script.internal.save;

import be.imgn.script.internal.layout.Limits;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;

/// The checks of a save's type table that need the whole table (milestone 7 design V4, V5, FMT6), each with
/// explicit work lists and memory linear in the table, and the lookups the decoder needs after them:
///
/// - **Containment** (V5): fields, variants, `Option` and `Result` contain their components; containment has no
///   cycle (a recursive type goes through a collection or a function type) and nests at most
///   [Limits#MAX_NESTING] levels, so that decoding a value never goes deeper.
/// - **Structural types** (`Option`, `Result`, `Array`, `List`, `Map`, function types) form no cycle among
///   themselves: every recursive type goes through a named one, as the language writes them, so walks of types
///   that stop at names end.
/// - **Map keys** (V4): a map's key type is a key type (`docs/language/09-collections.md` 9.1).
/// - **Each type once** (FMT6): no two entries are the same type, so two indices are equal exactly when the types
///   are, and [#indexOf(SavedType)] finds a structural type by its structure.
final class TypeTable {

    private static final byte UNVISITED = -1;
    private static final byte IN_PROGRESS = -2;

    /// The number of kinds a simple type may have: the kinds up to [SaveFormat#TYPE_COROUTINE].
    private static final int SIMPLE_KINDS = SaveFormat.TYPE_COROUTINE + 1;

    private final List<SavedType> types;
    private final int[] offsets;
    private final SaveInput input;

    /// The components of each type, in entry order: those of type `t` are `components[componentStart[t]]` to
    /// `components[componentStart[t + 1] - 1]`.
    private final int[] componentStart;
    private final int[] components;

    /// Whether each type is a script-value type, whose values a host variable's save holds (design 3.1): `i32`,
    /// `f32`, `bool`, `string`, `string?`, or a struct or an `Option` of such types.
    private final boolean[] scriptValues;

    /// The types sorted by structure, for the check of FMT6 and the lookups by structure.
    private int[] sorted = new int[0];

    private TypeTable(List<SavedType> types, int[] offsets, SaveInput input) {
        this.types = types;
        this.offsets = offsets;
        this.input = input;
        this.componentStart = new int[types.size() + 1];
        var total = 0L;
        for (var index = 0; index < types.size(); index++) {
            componentStart[index] = (int) total;
            total += componentCount(types.get(index));
        }
        componentStart[types.size()] = (int) total;
        this.components = new int[(int) total];
        this.scriptValues = new boolean[types.size()];
        for (var index = 0; index < types.size(); index++) {
            writeComponents(types.get(index), componentStart[index]);
        }
    }

    /// Checks `types`, whose entries start at `offsets` and whose component indices are in range, and returns the
    /// table of lookups.
    ///
    /// @throws be.imgn.script.InvalidSaveException if a check fails
    static TypeTable check(List<SavedType> types, int[] offsets, SaveInput input) {
        var table = new TypeTable(types, offsets, input);
        // The table's passes, the constructor's, the containment walk, the cycle check and the lists of the
        // uniqueness check, each visit every type and component a bounded number of times.
        SaveWork.charge(table.types.size() + (long) table.components.length + 1L);
        table.checkContainment();
        table.checkStructuralCycles();
        table.checkUnique();
        return table;
    }

    private static int componentCount(SavedType type) {
        return switch (type) {
            case SavedType.Struct struct -> struct.fields().size();
            case SavedType.Sum sum -> {
                var count = 0;
                SaveWork.charge(sum.variants().size());
                for (var variant : sum.variants()) {
                    count += variant.fields().size();
                }
                yield count;
            }
            case SavedType.Option _, SavedType.Sequence _ -> 1;
            case SavedType.Result _, SavedType.MapOf _ -> 2;
            case SavedType.Function function ->
                function.parameters().size() + (function.result() == SavedType.Function.NO_RESULT ? 0 : 1);
            case SavedType.Simple _, SavedType.JavaClass _ -> 0;
        };
    }

    private void writeComponents(SavedType type, int start) {
        switch (type) {
            case SavedType.Struct struct -> writeFields(struct.fields(), start);
            case SavedType.Sum sum -> {
                var next = start;
                for (var variant : sum.variants()) {
                    next = writeFields(variant.fields(), next);
                }
            }
            case SavedType.Option(var value) -> components[start] = value;
            case SavedType.Result(var value, var error) -> {
                components[start] = value;
                components[start + 1] = error;
            }
            case SavedType.Sequence(var _, var element) -> components[start] = element;
            case SavedType.MapOf(var key, var value) -> {
                components[start] = key;
                components[start + 1] = value;
            }
            case SavedType.Function function -> writeFunctionComponents(function, start);
            case SavedType.Simple _, SavedType.JavaClass _ -> {
                // No component.
            }
        }
    }

    /// Writes the types of `fields` from `start` and returns the position after them.
    private int writeFields(List<SavedType.Field> fields, int start) {
        var next = start;
        for (var field : fields) {
            components[next] = field.type();
            next++;
        }
        return next;
    }

    private void writeFunctionComponents(SavedType.Function function, int start) {
        var next = start;
        for (var parameter : function.parameters()) {
            components[next] = parameter;
            next++;
        }
        if (function.result() != SavedType.Function.NO_RESULT) {
            components[next] = function.result();
        }
    }

    /// Returns whether values of `type` contain the values of its components: a struct, a sum type, an `Option`
    /// or a `Result`.
    static boolean contains(SavedType type) {
        return type instanceof SavedType.Struct
                || type instanceof SavedType.Sum
                || type instanceof SavedType.Option
                || type instanceof SavedType.Result;
    }

    private static boolean isStructural(SavedType type) {
        return type instanceof SavedType.Option
                || type instanceof SavedType.Result
                || type instanceof SavedType.Sequence
                || type instanceof SavedType.MapOf
                || type instanceof SavedType.Function;
    }

    private static boolean isKeyScalar(SavedType type) {
        return type instanceof SavedType.Simple simple
                && simple.kind() != SaveFormat.TYPE_SUBSCRIPTION
                && simple.kind() != SaveFormat.TYPE_COROUTINE;
    }

    /// Walks containment depth first from every type, with a stack of at most [Limits#MAX_NESTING] types, finding
    /// each type's depth and whether it is a key type; then checks that each map's key type is one.
    private void checkContainment() {
        var count = types.size();
        var depths = new byte[count];
        Arrays.fill(depths, UNVISITED);
        var keyTypes = new boolean[count];
        var stack = new int[Limits.MAX_NESTING];
        var cursors = new int[Limits.MAX_NESTING];
        for (var root = 0; root < count; root++) {
            if (depths[root] == UNVISITED) {
                walkContainment(root, depths, keyTypes, stack, cursors);
            }
        }
        for (var index = 0; index < count; index++) {
            if (types.get(index) instanceof SavedType.MapOf(var key, var _) && !keyTypes[key]) {
                input.context().setPart("type", null, index);
                throw input.failure(
                        offsets[index], "the key type " + nameOf(key) + " of " + nameOf(index) + " cannot be a key");
            }
        }
    }

    private void walkContainment(int root, byte[] depths, boolean[] keyTypes, int[] stack, int[] cursors) {
        var height = 0;
        height = enter(root, depths, keyTypes, stack, cursors, height);
        while (height > 0) {
            var type = stack[height - 1];
            var cursor = cursors[height - 1];
            if (cursor < componentStart[type + 1] - componentStart[type]) {
                cursors[height - 1]++;
                var component = components[componentStart[type] + cursor];
                if (depths[component] == IN_PROGRESS) {
                    input.context().setPart("type", null, component);
                    throw input.failure(
                            offsets[component],
                            nameOf(component) + " contains itself without a collection or a function type between");
                }
                if (depths[component] == UNVISITED) {
                    height = enter(component, depths, keyTypes, stack, cursors, height);
                }
            } else {
                finish(type, depths, keyTypes);
                height--;
            }
        }
    }

    /// Enters `type`: a type that contains no other is finished at once; a containing one is pushed.
    private int enter(int type, byte[] depths, boolean[] keyTypes, int[] stack, int[] cursors, int height) {
        var saved = types.get(type);
        if (!contains(saved)) {
            depths[type] = 0;
            keyTypes[type] = isKeyScalar(saved);
            scriptValues[type] = isKeyScalar(saved);
            return height;
        }
        if (height == stack.length) {
            input.context().setPart("type", null, type);
            throw input.failure(offsets[type], "types nest more than " + Limits.MAX_NESTING + " levels deep");
        }
        depths[type] = IN_PROGRESS;
        stack[height] = type;
        cursors[height] = 0;
        return height + 1;
    }

    /// Finishes the containing type `type`, whose components are finished: one level deeper than the deepest,
    /// and a key type if all of them are.
    private void finish(int type, byte[] depths, boolean[] keyTypes) {
        var depth = 1;
        var key = true;
        var saved = types.get(type);
        var scriptValue = saved instanceof SavedType.Struct || saved instanceof SavedType.Option;
        for (var position = componentStart[type]; position < componentStart[type + 1]; position++) {
            var component = components[position];
            depth = Math.max(depth, depths[component] + 1);
            key &= keyTypes[component];
            scriptValue &= scriptValues[component];
        }
        scriptValues[type] = scriptValue;
        if (depth > Limits.MAX_NESTING) {
            input.context().setPart("type", null, type);
            throw input.failure(
                    offsets[type], "types nest " + depth + " levels deep; the limit is " + Limits.MAX_NESTING);
        }
        depths[type] = (byte) depth;
        keyTypes[type] = key;
    }

    /// Checks that structural types form no cycle among themselves, by removing those that no structural type
    /// refers to until none is left (Kahn's algorithm, no recursion).
    private void checkStructuralCycles() {
        var count = types.size();
        var references = new int[count];
        for (var index = 0; index < count; index++) {
            if (isStructural(types.get(index))) {
                for (var position = componentStart[index]; position < componentStart[index + 1]; position++) {
                    references[components[position]]++;
                }
            }
        }
        var ready = new int[count];
        var readyCount = 0;
        for (var index = 0; index < count; index++) {
            if (references[index] == 0) {
                ready[readyCount++] = index;
            }
        }
        var removed = 0;
        while (removed < readyCount) {
            var index = ready[removed++];
            if (isStructural(types.get(index))) {
                for (var position = componentStart[index]; position < componentStart[index + 1]; position++) {
                    var component = components[position];
                    references[component]--;
                    if (references[component] == 0) {
                        ready[readyCount++] = component;
                    }
                }
            }
        }
        if (removed < count) {
            var first = firstLeft(references);
            input.context().setPart("type", null, first);
            throw input.failure(offsets[first], nameOf(first) + " contains itself without a named type between");
        }
    }

    private static int firstLeft(int[] references) {
        var index = 0;
        while (references[index] == 0) {
            index++;
        }
        return index;
    }

    /// Checks that no two entries are the same type (FMT6) and keeps the order of the structural types for
    /// lookups. Named types and Java classes are told apart by their names, which are equal exactly when they are
    /// one object ([SaveInput]); structural types by sorting, their comparisons reading only component indices.
    private void checkUnique() {
        var structural = structuralIndices();
        var order = IndexSort.sorted(
                structural.length,
                (first, second) -> compare(types.get(structural[first]), types.get(structural[second])));
        sorted = new int[structural.length];
        for (var position = 0; position < order.length; position++) {
            sorted[position] = structural[order[position]];
        }
        var repeated = firstRepeatedByName();
        for (var position = 1; position < sorted.length; position++) {
            var index = sorted[position];
            if (compare(types.get(sorted[position - 1]), types.get(index)) == 0 && (repeated < 0 || index < repeated)) {
                repeated = index;
            }
        }
        if (repeated >= 0) {
            input.context().setPart("type", null, repeated);
            throw input.failure(offsets[repeated], nameOf(repeated) + " appears twice in the type table");
        }
    }

    /// Returns the indices of the structural types, in table order.
    private int[] structuralIndices() {
        var count = 0;
        for (var type : types) {
            if (isStructural(type)) {
                count++;
            }
        }
        var indices = new int[count];
        var next = 0;
        for (var index = 0; index < types.size(); index++) {
            if (isStructural(types.get(index))) {
                indices[next] = index;
                next++;
            }
        }
        return indices;
    }

    /// Returns the first index of a simple type, a named type or a Java class equal to an earlier one, or `-1`:
    /// a struct and a sum type of one name are the same type; Java classes are told apart by kind, name and
    /// nullability.
    private int firstRepeatedByName() {
        var simpleKinds = new boolean[SIMPLE_KINDS];
        // Each answers "met before?" only: never iterated.
        var namedTypes = new IdentityHashMap<String, Boolean>();
        var javaClasses = new IdentityHashMap<String, Integer>();
        for (var index = 0; index < types.size(); index++) {
            var met = switch (types.get(index)) {
                case SavedType.Simple(var kind) -> {
                    var earlier = simpleKinds[kind];
                    simpleKinds[kind] = true;
                    yield earlier;
                }
                case SavedType.Struct struct -> namedTypes.put(struct.name(), Boolean.TRUE) != null;
                case SavedType.Sum sum -> namedTypes.put(sum.name(), Boolean.TRUE) != null;
                case SavedType.JavaClass javaClass -> metJavaClass(javaClass, javaClasses);
                default -> false;
            };
            if (met) {
                SaveWork.charge(index + 1L);
                return index;
            }
        }
        SaveWork.charge(types.size());
        return -1;
    }

    /// Records the Java class `javaClass` among `met`, each name's kinds and nullabilities as bits, and returns
    /// whether it was met before.
    private static boolean metJavaClass(SavedType.JavaClass javaClass, IdentityHashMap<String, Integer> met) {
        var bit = (javaClass.kind() - SaveFormat.TYPE_DECLARED_CLASS) * 2 + (javaClass.nullable() ? 1 : 0);
        var flag = 1 << bit;
        var earlier = met.getOrDefault(javaClass.name(), 0);
        met.put(javaClass.name(), earlier | flag);
        return (earlier & flag) != 0;
    }

    /// Returns whether `type` is a script-value type: a host variable of that type saves its value.
    boolean isScriptValue(int type) {
        return scriptValues[type];
    }

    /// Returns the index of the structural type `probe` is, or `-1` if the table does not hold it.
    int indexOf(SavedType probe) {
        var low = 0;
        var high = sorted.length - 1;
        while (low <= high) {
            var middle = (low + high) >>> 1;
            var order = compare(types.get(sorted[middle]), probe);
            if (order == 0) {
                return sorted[middle];
            }
            if (order < 0) {
                low = middle + 1;
            } else {
                high = middle - 1;
            }
        }
        return -1;
    }

    /// Compares two types by structure: named types by name, whatever their kind, so that a struct and a sum type
    /// of one name are the same; structural types by kind and component indices; Java classes by kind, name and
    /// nullability.
    static int compare(SavedType first, SavedType second) {
        var order = Integer.compare(category(first), category(second));
        if (order != 0) {
            return order;
        }
        return switch (first) {
            case SavedType.Simple _ -> 0;
            case SavedType.JavaClass javaClass -> compareJavaClasses(javaClass, (SavedType.JavaClass) second);
            case SavedType.Struct struct -> struct.name().compareTo(nameOfNamed(second));
            case SavedType.Sum sum -> sum.name().compareTo(nameOfNamed(second));
            case SavedType.Option(var value) -> Integer.compare(value, ((SavedType.Option) second).value());
            case SavedType.Result result -> compareResults(result, (SavedType.Result) second);
            case SavedType.Sequence(var _, var element) ->
                Integer.compare(element, ((SavedType.Sequence) second).element());
            case SavedType.MapOf map -> compareMaps(map, (SavedType.MapOf) second);
            case SavedType.Function function -> compareFunctions(function, (SavedType.Function) second);
        };
    }

    /// Returns the category types are first ordered by: their kind, the same for structs and sum types.
    private static int category(SavedType type) {
        return type.kind() == SaveFormat.TYPE_SUM ? SaveFormat.TYPE_STRUCT : type.kind();
    }

    private static String nameOfNamed(SavedType type) {
        return type instanceof SavedType.Struct struct ? struct.name() : ((SavedType.Sum) type).name();
    }

    private static int compareJavaClasses(SavedType.JavaClass first, SavedType.JavaClass second) {
        var order = first.name().compareTo(second.name());
        return order != 0 ? order : Boolean.compare(first.nullable(), second.nullable());
    }

    private static int compareResults(SavedType.Result first, SavedType.Result second) {
        var order = Integer.compare(first.value(), second.value());
        return order != 0 ? order : Integer.compare(first.error(), second.error());
    }

    private static int compareMaps(SavedType.MapOf first, SavedType.MapOf second) {
        var order = Integer.compare(first.key(), second.key());
        return order != 0 ? order : Integer.compare(first.value(), second.value());
    }

    private static int compareFunctions(SavedType.Function first, SavedType.Function second) {
        var order =
                Integer.compare(first.parameters().size(), second.parameters().size());
        for (var index = 0; order == 0 && index < first.parameters().size(); index++) {
            order = Integer.compare(
                    first.parameters().get(index), second.parameters().get(index));
        }
        return order != 0 ? order : Integer.compare(first.result(), second.result());
    }

    private String nameOf(int index) {
        return SavedTypeNames.nameOf(types, index);
    }
}
