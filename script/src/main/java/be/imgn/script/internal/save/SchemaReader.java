package be.imgn.script.internal.save;

import be.imgn.script.internal.layout.Limits;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;

/// Reads and checks the `SCHEMA` section of a save (milestone 7 design 4.4, V2 to V5): its types, function
/// identities, events, codec names and enum classes, each table a count and its entries. Every index is checked
/// to be in range when read (the type table's own components against its count, since a component may come after
/// the type that uses it), every count against the bytes left before anything is allocated for it, and the type
/// table as a whole by [TypeTable].
final class SchemaReader {

    /// The fewest bytes of a type entry: its kind.
    private static final int TYPE_BYTES = 1;

    /// The fewest bytes of a field: its name and its type.
    private static final int FIELD_BYTES = 2;

    /// The fewest bytes of a variant: its name and its form.
    private static final int VARIANT_BYTES = 2;

    /// The fewest bytes of a function entry: kind, module, name, enclosing, ordinal, fingerprint and type.
    private static final int FUNCTION_BYTES = 6 + Long.BYTES;

    /// The fewest bytes of an event entry: its path and its parameter count.
    private static final int EVENT_BYTES = 2;

    /// The fewest bytes of an index.
    private static final int INDEX_BYTES = 1;

    private final SaveInput input;
    private final DecodeContext context;
    private List<SavedType> types = List.of();
    private int[] typeOffsets = new int[0];
    private int typeCount;

    /// The format version of the save: version 1 has no coroutine type, function or count.
    private final int version;

    private SchemaReader(SaveInput input, int version) {
        this.input = input;
        this.context = input.context();
        this.version = version;
    }

    /// Reads the section's content from `input` and returns the schema with its type table's lookups. A struct
    /// without fields must have a name `fieldlessStructs` accepts, if it is not `null` (V4's engine-struct rule,
    /// which only a restoring engine can check). From version 2, the section ends with the number of coroutines, at
    /// most `bytesAfter`, the bytes after the section, since each takes at least one (milestone 10 design 6.1).
    ///
    /// @throws be.imgn.script.InvalidSaveException if the section is malformed
    static CheckedSchema read(
            SaveInput input, @Nullable Predicate<String> fieldlessStructs, int version, long bytesAfter) {
        var reader = new SchemaReader(input, version);
        var table = reader.readTypes();
        if (fieldlessStructs != null) {
            reader.checkFieldlessStructs(fieldlessStructs);
        }
        context(input).nameTypesWith(index -> SavedTypeNames.nameOf(reader.types, index));
        var functions = reader.readFunctions();
        var events = reader.readEvents();
        var codecs = reader.readNames("codec");
        var enumClasses = reader.readNames("enum class");
        context(input).clearPart();
        var coroutineCount = version == SaveFormat.VERSION_1 ? 0 : reader.readCoroutineCount(bytesAfter);
        var schema = new SavedSchema(reader.types, functions, events, codecs, enumClasses, coroutineCount);
        return new CheckedSchema(schema, table);
    }

    private static DecodeContext context(SaveInput input) {
        return input.context();
    }

    private TypeTable readTypes() {
        typeCount = input.readCount(TYPE_BYTES, "types");
        types = new ArrayList<>(typeCount);
        typeOffsets = new int[typeCount];
        for (var index = 0; index < typeCount; index++) {
            context.setPart("type", null, index);
            typeOffsets[index] = input.position();
            types.add(readType());
        }
        context.clearPart();
        return TypeTable.check(types, typeOffsets, input);
    }

    /// Checks that each struct without fields has a name `fieldlessStructs` accepts: a value of one costs a byte
    /// in the save, and would cost the width of a struct of the restoring code with fields (R2-S1).
    private void checkFieldlessStructs(Predicate<String> fieldlessStructs) {
        for (var index = 0; index < types.size(); index++) {
            if (types.get(index) instanceof SavedType.Struct struct
                    && struct.fields().isEmpty()
                    && !fieldlessStructs.test(struct.name())) {
                context.setPart("type", null, index);
                throw input.failure(
                        typeOffsets[index],
                        "the struct " + BoundedText.quoted(struct.name())
                                + " has no fields, and the engine declares no struct of that name without fields");
            }
        }
    }

    /// Returns the simple type of kind `kind`, read at `offset`, which came with the format version `since`.
    private SavedType simpleSince(int kind, int since, int offset) {
        if (version < since) {
            throw input.failure(offset, "unknown type kind " + kind + " in format " + version);
        }
        return SavedType.Simple.of(kind);
    }

    private SavedType readType() {
        var offset = input.position();
        var kind = input.readByte();
        return switch (kind) {
            case SaveFormat.TYPE_I32,
                    SaveFormat.TYPE_F32,
                    SaveFormat.TYPE_BOOL,
                    SaveFormat.TYPE_STRING,
                    SaveFormat.TYPE_NULLABLE_STRING,
                    SaveFormat.TYPE_SUBSCRIPTION,
                    SaveFormat.TYPE_UNIT -> SavedType.Simple.of(kind);
            case SaveFormat.TYPE_COROUTINE -> simpleSince(kind, SaveFormat.VERSION_2, offset);
            case SaveFormat.TYPE_I64 -> simpleSince(kind, SaveFormat.VERSION, offset);
            case SaveFormat.TYPE_DECLARED_CLASS, SaveFormat.TYPE_OPAQUE_CLASS ->
                new SavedType.JavaClass(kind, input.readString("a class name"), input.readFlag("a nullable"));
            case SaveFormat.TYPE_STRUCT -> readStruct(offset);
            case SaveFormat.TYPE_SUM -> readSum(offset);
            case SaveFormat.TYPE_OPTION -> new SavedType.Option(readTypeIndex());
            case SaveFormat.TYPE_RESULT -> new SavedType.Result(readTypeIndex(), readTypeIndex());
            case SaveFormat.TYPE_ARRAY, SaveFormat.TYPE_LIST -> new SavedType.Sequence(kind, readTypeIndex());
            case SaveFormat.TYPE_MAP -> new SavedType.MapOf(readTypeIndex(), readTypeIndex());
            case SaveFormat.TYPE_FUNCTION -> readFunctionType(offset);
            default -> throw input.failure(offset, "unknown type kind " + kind);
        };
    }

    private int readTypeIndex() {
        return input.readIndex(typeCount, "type");
    }

    private SavedType.Struct readStruct(int offset) {
        var name = input.readString("a struct name");
        var count = input.readCount(FIELD_BYTES, "fields");
        var fields = new ArrayList<SavedType.Field>(count);
        for (var index = 0; index < count; index++) {
            fields.add(new SavedType.Field(input.readString("a field name"), readTypeIndex()));
        }
        requireUniqueFields(fields, offset, name, null);
        return new SavedType.Struct(name, fields);
    }

    private SavedType.Sum readSum(int offset) {
        var name = input.readString("a sum type name");
        var countOffset = input.position();
        var count = input.readCount(VARIANT_BYTES, "variants");
        if (count > Limits.MAX_VARIANTS) {
            throw input.failure(countOffset, count + " variants: the limit is " + Limits.MAX_VARIANTS);
        }
        var variants = new ArrayList<SavedType.Variant>(count);
        for (var index = 0; index < count; index++) {
            variants.add(readVariant(offset, name));
        }
        var repeated = IndexSort.firstRepeatedName(variants, SavedType.Variant::name);
        if (repeated >= 0) {
            var repeatedName = variants.get(repeated).name();
            throw input.failure(
                    offset,
                    "the variant " + BoundedText.quoted(repeatedName) + " appears twice in "
                            + BoundedText.of(BoundedText.MESSAGE_LENGTH, name));
        }
        return new SavedType.Sum(name, variants);
    }

    private SavedType.Variant readVariant(int offset, String typeName) {
        var name = input.readString("a variant name");
        var formOffset = input.position();
        var form = input.readByte();
        if (form == SaveFormat.VARIANT_UNIT) {
            return new SavedType.Variant(name, form, List.of());
        }
        if (form != SaveFormat.VARIANT_POSITIONAL && form != SaveFormat.VARIANT_NAMED) {
            throw input.failure(formOffset, "unknown variant form " + form);
        }
        var named = form == SaveFormat.VARIANT_NAMED;
        var count = input.readCount(named ? FIELD_BYTES : INDEX_BYTES, "fields");
        var fields = new ArrayList<SavedType.Field>(count);
        for (var index = 0; index < count; index++) {
            var fieldName = named ? input.readString("a field name") : null;
            fields.add(new SavedType.Field(fieldName, readTypeIndex()));
        }
        if (named) {
            requireUniqueFields(fields, offset, typeName, name);
        }
        return new SavedType.Variant(name, form, fields);
    }

    /// Checks that the named `fields` of the type `typeName`, or of its variant `variant` if not `null`, are
    /// distinct; the owner's text is built only for the message.
    private void requireUniqueFields(
            List<SavedType.Field> fields, int offset, String typeName, @Nullable String variant) {
        var repeated = IndexSort.firstRepeatedName(fields, SchemaReader::nameOf);
        if (repeated >= 0) {
            var owner = variant == null ? typeName : typeName + "." + variant;
            throw input.failure(
                    offset,
                    "the field " + BoundedText.quoted(nameOf(fields.get(repeated))) + " appears twice in "
                            + BoundedText.of(BoundedText.MESSAGE_LENGTH, owner));
        }
    }

    private static String nameOf(SavedType.Field field) {
        return String.valueOf(field.name());
    }

    private SavedType.Function readFunctionType(int offset) {
        var count = input.readCount(INDEX_BYTES, "parameters");
        if (count > Limits.MAX_FUNCTION_VALUE_PARAMETER_SLOTS) {
            throw input.failure(
                    offset,
                    "a function type of " + count + " parameters: the limit is "
                            + Limits.MAX_FUNCTION_VALUE_PARAMETER_SLOTS + " parameter slots");
        }
        var parameters = new ArrayList<Integer>(count);
        for (var index = 0; index < count; index++) {
            parameters.add(readTypeIndex());
        }
        var result = input.readFlag("a result") ? readTypeIndex() : SavedType.Function.NO_RESULT;
        return new SavedType.Function(parameters, result);
    }

    private List<SavedFunctionEntry> readFunctions() {
        var count = input.readCount(FUNCTION_BYTES, "functions");
        var functions = new ArrayList<SavedFunctionEntry>(count);
        var lambdaDepths = new int[count];
        for (var index = 0; index < count; index++) {
            context.setPart("function", null, index);
            functions.add(new FunctionEntryReader(input, types, functions, lambdaDepths, version).read(index));
        }
        checkCallees(functions);
        context.clearPart();
        return functions;
    }

    /// Checks that the callee of each `wait f(args)` state of each coroutine function of `functions` is a coroutine
    /// function entry (milestone 10 design 6.3), which may come after its caller.
    private void checkCallees(List<SavedFunctionEntry> functions) {
        for (var index = 0; index < functions.size(); index++) {
            var coroutine = functions.get(index).coroutine();
            if (coroutine == null) {
                continue;
            }
            for (var state = 0; state < coroutine.states().size(); state++) {
                var callee = coroutine.states().get(state).callee();
                if (callee >= 0
                        && (callee >= functions.size()
                                || functions.get(callee).kind() != SaveFormat.FUNCTION_COROUTINE)) {
                    context.setPart("function", null, index);
                    throw input.failure(
                            coroutine.offset(),
                            "the callee " + callee + " of state " + (state + 1) + " is no coroutine function");
                }
            }
        }
    }

    /// Reads the number of coroutines, which ends the section from version 2, at most `bytesAfter`.
    private int readCoroutineCount(long bytesAfter) {
        var offset = input.position();
        var count = input.readVarint();
        if (count > bytesAfter) {
            throw input.failure(offset, count + " coroutines, but only " + bytesAfter + " bytes follow the section");
        }
        SaveWork.charge(count + 1);
        return (int) count;
    }

    private List<SavedEvent> readEvents() {
        var count = input.readCount(EVENT_BYTES, "events");
        var events = new ArrayList<SavedEvent>(count);
        var paths = new ArrayList<String>(count);
        var offsets = new int[count];
        for (var index = 0; index < count; index++) {
            context.setPart("event", null, index);
            offsets[index] = input.position();
            var path = input.readString("an event path");
            var parameterCount = input.readCount(INDEX_BYTES, "parameters");
            var parameters = new ArrayList<Integer>(parameterCount);
            for (var parameter = 0; parameter < parameterCount; parameter++) {
                parameters.add(readTypeIndex());
            }
            events.add(new SavedEvent(path, parameters));
            paths.add(path);
        }
        requireUnique(paths, offsets, "event", "the event");
        return events;
    }

    private List<String> readNames(String what) {
        var count = input.readCount(1, what + " names");
        var names = new ArrayList<String>(count);
        var offsets = new int[count];
        for (var index = 0; index < count; index++) {
            context.setPart(what, null, index);
            offsets[index] = input.position();
            names.add(input.readString("a name"));
        }
        requireUnique(names, offsets, what, "the " + what);
        return names;
    }

    /// Checks that `names`, read at `offsets`, are distinct, naming each entry `label` and its name `what`.
    void requireUnique(List<String> names, int[] offsets, String label, String what) {
        var repeated = IndexSort.firstRepeatedName(names);
        if (repeated >= 0) {
            context.setPart(label, null, repeated);
            throw input.failure(
                    offsets[repeated], what + " " + BoundedText.quoted(names.get(repeated)) + " appears twice");
        }
        context.clearPart();
    }

    /// A schema checked whole, with the lookups of its type table.
    ///
    /// @param schema the schema
    /// @param table the checked type table
    record CheckedSchema(SavedSchema schema, TypeTable table) {}
}
