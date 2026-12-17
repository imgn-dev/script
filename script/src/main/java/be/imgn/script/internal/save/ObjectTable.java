package be.imgn.script.internal.save;

/// What the decoder keeps of each object of a save's `OBJECTS` section and of each entry of its Java table, to
/// check the references to them (milestone 7 design V7, V10, V11): each object's kind, type (or function, or
/// event), owner, offset and flags, and whether each Java entry is referenced. Memory is a few bytes per object,
/// each of which takes at least two bytes of input.
final class ObjectTable {

    private static final byte REFERENCED = 1;
    private static final byte ACTIVE = 2;
    private static final byte LISTED = 4;

    private final SaveInput input;
    private final SavedSchema schema;
    private final boolean[] javaReferenced;
    private final int[] javaOffsets;
    private byte[] kinds = new byte[0];
    private int[] types = new int[0];
    private int[] owners = new int[0];
    private int[] offsets = new int[0];
    private byte[] flags = new byte[0];

    /// Each collection's length: an array's or a list's elements, a map's entries; 0 for another object.
    private int[] lengths = new int[0];

    /// The objects a reference may name: those before the object being read, or all of them in the roots.
    private int readable;

    ObjectTable(SaveInput input, SavedSchema schema, int javaCount) {
        this.input = input;
        this.schema = schema;
        this.javaReferenced = new boolean[javaCount];
        this.javaOffsets = new int[javaCount];
    }

    /// Records that the Java table's entry `index` was read at `offset`.
    void defineJavaEntry(int index, int offset) {
        javaOffsets[index] = offset;
    }

    /// Makes room for `count` objects, whose count was checked against the bytes left.
    void allocate(int count) {
        kinds = new byte[count];
        types = new int[count];
        owners = new int[count];
        offsets = new int[count];
        flags = new byte[count];
        lengths = new int[count];
    }

    /// Returns the number of objects.
    int count() {
        return kinds.length;
    }

    /// Makes the objects below `limit` the ones a reference may name.
    void allowReferencesBelow(int limit) {
        readable = limit;
    }

    /// Records the object `index`, read at `offset`: of kind `kind` and type `type`.
    void define(int index, int offset, int kind, int type) {
        kinds[index] = (byte) kind;
        types[index] = type;
        offsets[index] = offset;
    }

    /// Records the length of the collection `index`: its elements, or its entries for a map.
    void setLength(int index, int length) {
        lengths[index] = length;
    }

    /// Returns the length of the collection a collection leaf `value` (object index + 1, 0 for the empty constant)
    /// refers to, which [#checkCollection] checked.
    int lengthOf(int value) {
        return value == 0 ? 0 : lengths[value - 1];
    }

    /// Records the subscription `index`, read at `offset`: active on `event`, owned by `owner`, or cancelled.
    void defineSubscription(int index, int offset, boolean active, int event, int owner) {
        define(index, offset, SaveFormat.OBJECT_SUBSCRIPTION, event);
        owners[index] = owner;
        if (active) {
            flags[index] |= ACTIVE;
        }
    }

    /// Checks a Java value leaf `value` (index + 1, 0 for `null`) of a type nullable or not, read at `offset`.
    void checkJavaValue(long value, boolean nullable, int offset) {
        if (value == 0) {
            if (!nullable) {
                throw input.failure(offset, "a null where the type is not nullable");
            }
            return;
        }
        if (value > javaReferenced.length) {
            throw input.failure(
                    offset, "Java value " + (value - 1) + " does not exist: there are " + javaReferenced.length);
        }
        javaReferenced[(int) value - 1] = true;
    }

    /// Checks a collection leaf `value` (object index + 1, 0 for the empty constant) of type `type`, read at
    /// `offset`: the object exists, comes before, is of the type's kind and of the type itself (V7, V11).
    void checkCollection(long value, int type, int offset) {
        if (value == 0) {
            return;
        }
        var index = checkObject(value - 1, offset);
        var expectedKind =
                schema.type(type).kind() == SaveFormat.TYPE_MAP ? SaveFormat.OBJECT_MAP : SaveFormat.OBJECT_LIST;
        if (kinds[index] != expectedKind) {
            throw input.failure(
                    offset,
                    "object " + index + " is " + kindName(kinds[index]) + " where " + typeName(type) + " is expected");
        }
        if (types[index] != type) {
            throw input.failure(
                    offset,
                    "object " + index + " is of type " + typeName(types[index]) + " where " + typeName(type)
                            + " is expected");
        }
    }

    /// Checks a function value leaf `value`, `(n << 2) | f` (design 4.2), of function type `type`, read at `offset`:
    /// an object of a function of that type, the constant of such a function that has one, or an unavailable
    /// value of such a function; `f = 3` is malformed (V11, R2-S3).
    void checkFunctionValue(long value, int type, int offset) {
        var flag = (int) (value & ((1 << SaveFormat.REFERENCE_FLAG_BITS) - 1));
        var number = value >>> SaveFormat.REFERENCE_FLAG_BITS;
        int function;
        switch (flag) {
            case SaveFormat.REFERENCE_OBJECT -> {
                var index = checkObject(number, offset);
                if (kinds[index] != SaveFormat.OBJECT_FUNCTION) {
                    throw input.failure(
                            offset,
                            "object " + index + " is " + kindName(kinds[index])
                                    + " where a function value is expected");
                }
                function = types[index];
            }
            case SaveFormat.REFERENCE_CONSTANT -> {
                function = checkFunction(number, offset);
                if (!schema.functions().get(function).hasConstant()) {
                    throw input.failure(offset, "function " + function + " has captures: it has no constant");
                }
            }
            case SaveFormat.REFERENCE_UNAVAILABLE -> function = checkFunction(number, offset);
            default -> throw input.failure(offset, "a malformed function reference");
        }
        var functionType = schema.functions().get(function).type();
        if (functionType != type) {
            throw input.failure(
                    offset,
                    "function " + function + " is of type " + typeName(functionType) + " where " + typeName(type)
                            + " is expected");
        }
    }

    private int checkFunction(long number, int offset) {
        var count = schema.functions().size();
        if (number >= count) {
            throw input.failure(offset, "function " + number + " does not exist: there are " + count);
        }
        return (int) number;
    }

    /// Checks a subscription leaf `value`, an object index, read at `offset`.
    void checkSubscription(long value, int offset) {
        var index = checkObject(value, offset);
        if (kinds[index] != SaveFormat.OBJECT_SUBSCRIPTION) {
            throw input.failure(
                    offset, "object " + index + " is " + kindName(kinds[index]) + " where a subscription is expected");
        }
    }

    /// Checks a coroutine leaf `value`, the index of an entry of `COROUTINES`, read at `offset` (milestone 10 design
    /// 6.1).
    void checkCoroutine(long value, int offset) {
        var count = schema.coroutineCount();
        if (value >= count) {
            throw input.failure(offset, "coroutine " + value + " does not exist: there are " + count);
        }
    }

    /// Checks that the object `number` exists and may be named here, marks it referenced and returns its index.
    private int checkObject(long number, int offset) {
        if (number >= kinds.length) {
            throw input.failure(offset, "object " + number + " does not exist: there are " + kinds.length);
        }
        if (number >= readable) {
            throw input.failure(offset, "a reference to object " + number + ", which is not written before");
        }
        var index = (int) number;
        flags[index] |= REFERENCED;
        return index;
    }

    /// Lists the object `number`, read at `offset`, in the registry list of `event`, after subscriptions of owners
    /// up to `previousOwner`, and returns its owner (V10).
    int list(long number, int event, int previousOwner, int offset) {
        var index = checkObject(number, offset);
        if (kinds[index] != SaveFormat.OBJECT_SUBSCRIPTION || (flags[index] & ACTIVE) == 0) {
            throw input.failure(offset, "object " + index + " is not an active subscription");
        }
        if (types[index] != event) {
            throw input.failure(
                    offset, "the subscription " + index + " is to event " + types[index] + ", not " + event);
        }
        if ((flags[index] & LISTED) != 0) {
            throw input.failure(offset, "the subscription " + index + " is listed twice");
        }
        if (owners[index] < previousOwner) {
            throw input.failure(
                    offset,
                    "the subscription " + index + " of module " + owners[index] + " comes after one of module "
                            + previousOwner + ": the list is not in dispatch order");
        }
        flags[index] |= LISTED;
        return owners[index];
    }

    /// Checks that every object and every Java entry is referenced (V7) and every active subscription listed
    /// (V10), naming the first that is not.
    void checkComplete() {
        for (var index = 0; index < kinds.length; index++) {
            if ((flags[index] & REFERENCED) == 0) {
                input.context().enterSection("OBJECTS");
                input.context().setObject(index);
                throw input.failure(offsets[index], "object " + index + " is not referenced");
            }
            if ((flags[index] & ACTIVE) != 0 && (flags[index] & LISTED) == 0) {
                input.context().enterSection("OBJECTS");
                input.context().setObject(index);
                throw input.failure(offsets[index], "the active subscription " + index + " is in no registry list");
            }
        }
        for (var index = 0; index < javaReferenced.length; index++) {
            if (!javaReferenced[index]) {
                input.context().enterSection("JAVA");
                throw input.failure(javaOffsets[index], "Java value " + index + " is not referenced");
            }
        }
    }

    private String typeName(int type) {
        return SavedTypeNames.nameOf(schema.types(), type);
    }

    private static String kindName(int kind) {
        return switch (kind) {
            case SaveFormat.OBJECT_LIST -> "a list";
            case SaveFormat.OBJECT_MAP -> "a map";
            case SaveFormat.OBJECT_FUNCTION -> "a function value";
            default -> "a subscription";
        };
    }
}
