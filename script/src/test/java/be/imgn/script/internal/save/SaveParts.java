package be.imgn.script.internal.save;

/// Pieces of hand-written saves (milestone 7 design 4): type entries, schemas, modules and whole files, each
/// string a new string of the file. Tests break one piece at a time.
final class SaveParts {

    /// The four empty tables of `SCHEMA` after the types: functions, events, codecs, enum classes.
    static final String NO_FUNCTIONS_EVENTS_CODECS_OR_ENUMS = "00 00 00 00";

    private SaveParts() {}

    static SaveBytes types(SaveBytes... entries) {
        var bytes = new SaveBytes().varint(entries.length);
        for (var entry : entries) {
            bytes.append(entry);
        }
        return bytes;
    }

    static SaveBytes i32() {
        return new SaveBytes().u8(SaveFormat.TYPE_I32);
    }

    static SaveBytes f32() {
        return new SaveBytes().u8(SaveFormat.TYPE_F32);
    }

    static SaveBytes bool() {
        return new SaveBytes().u8(SaveFormat.TYPE_BOOL);
    }

    static SaveBytes string() {
        return new SaveBytes().u8(SaveFormat.TYPE_STRING);
    }

    static SaveBytes nullableString() {
        return new SaveBytes().u8(SaveFormat.TYPE_NULLABLE_STRING);
    }

    static SaveBytes unit() {
        return new SaveBytes().u8(SaveFormat.TYPE_UNIT);
    }

    static SaveBytes subscription() {
        return new SaveBytes().u8(SaveFormat.TYPE_SUBSCRIPTION);
    }

    static SaveBytes declaredClass(String name, boolean nullable) {
        return new SaveBytes().u8(SaveFormat.TYPE_DECLARED_CLASS).string(name).u8(nullable ? 1 : 0);
    }

    static SaveBytes opaqueClass(String name) {
        return new SaveBytes().u8(SaveFormat.TYPE_OPAQUE_CLASS).string(name).u8(0);
    }

    static SaveBytes list(int element) {
        return new SaveBytes().u8(SaveFormat.TYPE_LIST).varint(element);
    }

    static SaveBytes array(int element) {
        return new SaveBytes().u8(SaveFormat.TYPE_ARRAY).varint(element);
    }

    static SaveBytes map(int key, int value) {
        return new SaveBytes().u8(SaveFormat.TYPE_MAP).varint(key).varint(value);
    }

    static SaveBytes option(int value) {
        return new SaveBytes().u8(SaveFormat.TYPE_OPTION).varint(value);
    }

    static SaveBytes result(int value, int error) {
        return new SaveBytes().u8(SaveFormat.TYPE_RESULT).varint(value).varint(error);
    }

    /// A function type of the parameter types `parameters` and the result `result`, `-1` for none.
    static SaveBytes function(int result, int... parameters) {
        var bytes = new SaveBytes().u8(SaveFormat.TYPE_FUNCTION).varint(parameters.length);
        for (var parameter : parameters) {
            bytes.varint(parameter);
        }
        return result < 0 ? bytes.u8(0) : bytes.u8(1).varint(result);
    }

    /// A struct `name` of fields named `f0`, `f1`, ... of the types `fields`.
    static SaveBytes struct(String name, int... fields) {
        var bytes = new SaveBytes().u8(SaveFormat.TYPE_STRUCT).string(name).varint(fields.length);
        for (var index = 0; index < fields.length; index++) {
            bytes.string("f" + index).varint(fields[index]);
        }
        return bytes;
    }

    /// A sum type `name` of variants named `V0`, `V1`, ..., each unit if its type is `-1`, else positional with
    /// one field of that type.
    static SaveBytes sum(String name, int... variants) {
        var bytes = new SaveBytes().u8(SaveFormat.TYPE_SUM).string(name).varint(variants.length);
        for (var index = 0; index < variants.length; index++) {
            bytes.string("V" + index);
            if (variants[index] < 0) {
                bytes.u8(SaveFormat.VARIANT_UNIT);
            } else {
                bytes.u8(SaveFormat.VARIANT_POSITIONAL, 1).varint(variants[index]);
            }
        }
        return bytes;
    }

    /// The `SCHEMA` section of the types `types` alone.
    static SaveBytes schema(SaveBytes types) {
        return new SaveBytes().append(types).hex(NO_FUNCTIONS_EVENTS_CODECS_OR_ENUMS);
    }

    /// The `SCHEMA` section of the types `types`, the function table `functions` (count included) and the event
    /// table `events` (count included).
    static SaveBytes schema(SaveBytes types, SaveBytes functions, SaveBytes events) {
        return new SaveBytes().append(types).append(functions).append(events).hex("00 00");
    }

    /// A named function entry `name` of module `module`, of type `type`.
    static SaveBytes namedFunction(String module, String name, int type) {
        return new SaveBytes()
                .u8(SaveFormat.FUNCTION_NAMED)
                .string(module)
                .string(name)
                .u8(0, 0)
                .i64(0)
                .varint(type);
    }

    /// A lambda entry of module `module` in the function `enclosing`, of type `type`, capturing one variable
    /// per type of `captures`, named `c0`, `c1`, ...
    static SaveBytes lambda(String module, int enclosing, int type, int... captures) {
        var bytes = new SaveBytes()
                .u8(SaveFormat.FUNCTION_LAMBDA)
                .string(module)
                .string("<lambda>")
                .varint(enclosing + 1L)
                .u8(0)
                .i64(0x1234)
                .varint(type)
                .varint(captures.length);
        for (var index = 0; index < captures.length; index++) {
            bytes.string("c" + index).varint(captures[index]);
        }
        return bytes;
    }

    /// An event entry `path` of the parameter types `parameters`.
    static SaveBytes event(String path, int... parameters) {
        var bytes = new SaveBytes().string(path).varint(parameters.length);
        for (var parameter : parameters) {
            bytes.varint(parameter);
        }
        return bytes;
    }

    /// The `MODULES` section of one module `m` of `var` variables named `v0`, `v1`, ... of the types `types`.
    static SaveBytes module(int... types) {
        var bytes = new SaveBytes().u8(1).string("m").varint(types.length);
        for (var index = 0; index < types.length; index++) {
            bytes.string("v" + index).u8(1).varint(types[index]);
        }
        return bytes;
    }

    /// Returns the save of the four sections given, the others those of a VM without modules.
    static byte[] save(SaveBytes schema, SaveBytes modules, SaveBytes objects, SaveBytes roots) {
        return new SaveFileBuilder()
                .section(SaveFormat.SECTION_SCHEMA, schema)
                .section(SaveFormat.SECTION_MODULES, modules)
                .section(SaveFormat.SECTION_OBJECTS, objects)
                .section(SaveFormat.SECTION_ROOTS, roots)
                .build();
    }

    /// Returns the save of one module of variables of the types `variableTypes`, the types `types`, no object,
    /// and the roots `values` followed by no registry list.
    static byte[] withRoots(SaveBytes types, int[] variableTypes, SaveBytes values) {
        return save(schema(types), module(variableTypes), new SaveBytes().u8(0), values.u8(0));
    }
}
