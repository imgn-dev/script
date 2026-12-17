package be.imgn.script.internal.save;

import be.imgn.script.internal.runtime.support.ProbeBudget;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Predicate;
import java.util.zip.CRC32C;
import org.jspecify.annotations.Nullable;

/// The one decoder of saves (milestone 7 design 6): reads untrusted bytes section by section, checks every rule
/// that needs the file alone (V1 to V3, V4 but the engine-struct rule, V5, V7 and V9 to V12; plan refinement 4),
/// and delivers each part to a [SaveSink] once it is checked. `SavedVm.parse` decodes into a sink that keeps the
/// module directory; `restore` decodes the parsed bytes again into one that builds objects, so one code path
/// decides what is valid.
///
/// Allocation is linear in the input: every count is checked against the bytes left before anything is allocated
/// for it (V2), the type table's checks and the objects' table take a few bytes per entry, and sequences allocate
/// their columns only. Time is linear but for the rebuilding of map indices, whose probes a [ProbeBudget] of 64
/// units per input byte bounds (V9), the sort of the structural types (FMT6, `n log n`), and the hashing of each new
/// string ([SaveInput]); names are compared by identity, and a lambda's enclosing chain is bounded (V4). Each loop
/// the input controls reaches [be.imgn.script.internal.runtime.support.RuntimeHooks#SAVE_WORK] through
/// [SaveWork], for tests. Nothing recurses on data. Malformed bytes throw [be.imgn.script.InvalidSaveException],
/// nothing else; a save in the identity mode of a reload's round trip is malformed here, since no identity table is
/// given (plan refinement 9).
public final class SaveDecoder {

    private static final int MAGIC_LENGTH = 8;
    private static final int HEADER_LENGTH = MAGIC_LENGTH + Integer.BYTES;
    private static final int TRAILER_LENGTH = Integer.BYTES;
    private static final long UNSIGNED_INT_MASK = 0xFFFF_FFFFL;

    /// The names of the sections, by kind.
    private static final List<String> SECTION_NAMES = List.of(
            "", "SCHEMA", "MODULES", "HOST", "JAVA", "OBJECTS", "ROOTS", "GENERATOR", "HOST_ARRAYS", "COROUTINES");

    /// The fewest bytes of a module entry: its name and its variable count.
    private static final int MODULE_BYTES = 2;

    /// The fewest bytes of a variable or host variable entry: its name, a flag and its type.
    private static final int VARIABLE_BYTES = 3;

    /// The fewest bytes of a Java table entry: its kind, its codec or class, and its block length or name.
    private static final int JAVA_ENTRY_BYTES = 3;

    /// The fewest bytes of an entry of a reload's identity table: its kind and its index.
    private static final int IDENTITY_ENTRY_BYTES = 2;

    private final byte[] bytes;
    private final SaveSink sink;
    private final DecodeContext context = new DecodeContext();
    private final SaveInput input;
    private final ProbeBudget budget;

    /// What accepts the name of a struct without fields, `null` to accept any (plan refinement 4).
    private final @Nullable Predicate<String> fieldlessStructs;

    /// The identity table of a reload's round trip, whose bytes only this decoder reads; `null` for a save.
    private final @Nullable IdentityTable identities;

    /// Where the file's sections end, while a section is read.
    private int outerLimit;

    /// The format version of the save, once its header is read.
    private int version = SaveFormat.VERSION;

    private SavedSchema schema = new SavedSchema(List.of(), List.of(), List.of(), List.of(), List.of());
    private TypeTable table;
    private List<SavedModule> modules = List.of();
    private List<SavedHostVariable> hostVariables = List.of();
    private ObjectTable objects;

    private SaveDecoder(
            byte[] bytes,
            SaveSink sink,
            @Nullable Predicate<String> fieldlessStructs,
            @Nullable IdentityTable identities) {
        this.identities = identities;
        this.bytes = bytes;
        this.sink = sink;
        this.fieldlessStructs = fieldlessStructs;
        this.input = new SaveInput(bytes, bytes.length, context);
        this.budget = ProbeBudget.forInput(bytes.length);
        this.objects = new ObjectTable(input, schema, 0);
        this.table = TypeTable.check(List.of(), new int[0], input);
    }

    /// Parses `bytes` and returns their format version and module names.
    ///
    /// @throws be.imgn.script.InvalidSaveException if the bytes are not a well-formed save
    public static SaveDirectory parse(byte[] bytes) {
        var sink = new DirectorySink();
        var version = decode(bytes, sink);
        return new SaveDirectory(
                version,
                sink.moduleNames(),
                sink.holdsGenerator(),
                sink.generatorOffset(),
                sink.ticksPerSecond(),
                sink.clockOffset());
    }

    /// Decodes `bytes` into `sink` and returns their format version.
    ///
    /// @throws be.imgn.script.InvalidSaveException if the bytes are not a well-formed save
    public static int decode(byte[] bytes, SaveSink sink) {
        return decode(bytes, sink, null);
    }

    /// Decodes `bytes` into `sink` and returns their format version, as [#decode(byte[], SaveSink)] does, and
    /// also checks V4's engine-struct rule, which needs the restoring engine: the name of each struct without
    /// fields must be one `fieldlessStructs` accepts, if it is not `null`.
    ///
    /// @throws be.imgn.script.InvalidSaveException if the bytes are not a well-formed save, or a struct without
    ///     fields has a name `fieldlessStructs` refuses
    public static int decode(byte[] bytes, SaveSink sink, @Nullable Predicate<String> fieldlessStructs) {
        return decode(bytes, sink, fieldlessStructs, null);
    }

    /// Decodes `bytes`, written in the identity mode of a reload's round trip with `identities` (plan refinement
    /// 9), or a save if `identities` is `null`, into `sink`, as [#decode(byte[], SaveSink, Predicate)] does.
    ///
    /// @throws be.imgn.script.InvalidSaveException if the bytes are not well formed
    public static int decode(
            byte[] bytes,
            SaveSink sink,
            @Nullable Predicate<String> fieldlessStructs,
            @Nullable IdentityTable identities) {
        var decoder = new SaveDecoder(bytes, sink, fieldlessStructs, identities);
        var version = decoder.readFrame();
        decoder.version = version;
        decoder.readSections();
        return version;
    }

    /// Reads the magic and the version, and checks the CRC32C of everything before the trailer (V1, FMT9).
    private int readFrame() {
        var magic = SaveFormat.magic();
        if (bytes.length < MAGIC_LENGTH || !Arrays.equals(bytes, 0, MAGIC_LENGTH, magic, 0, MAGIC_LENGTH)) {
            throw SaveInput.failureWithoutContext(0, "invalid save at byte 0: not a save of imgn script");
        }
        if (bytes.length < HEADER_LENGTH + TRAILER_LENGTH) {
            throw SaveInput.failureWithoutContext(
                    bytes.length, "invalid save at byte " + bytes.length + ": the save ends inside its header");
        }
        input.moveTo(MAGIC_LENGTH);
        var version = input.readInt() & UNSIGNED_INT_MASK;
        if (version > SaveFormat.VERSION) {
            throw SaveInput.failureWithoutContext(
                    MAGIC_LENGTH,
                    "this save was written in format " + version + "; this engine reads formats up to "
                            + SaveFormat.VERSION);
        }
        if (version < SaveFormat.VERSION_1) {
            throw SaveInput.failureWithoutContext(
                    MAGIC_LENGTH, "invalid save at byte " + MAGIC_LENGTH + ": unknown format version " + version);
        }
        var trailer = bytes.length - TRAILER_LENGTH;
        var crc = new CRC32C();
        crc.update(bytes, 0, trailer);
        input.moveTo(trailer);
        if (input.readInt() != (int) crc.getValue()) {
            throw SaveInput.failureWithoutContext(
                    trailer, "invalid save at byte " + trailer + ": the checksum does not match; the file is damaged");
        }
        input.moveTo(HEADER_LENGTH);
        input.limitTo(trailer);
        return (int) version;
    }

    private void readSections() {
        readSection(SaveFormat.SECTION_SCHEMA, this::readSchema);
        readSection(SaveFormat.SECTION_MODULES, this::readModules);
        readSection(SaveFormat.SECTION_HOST, this::readHostVariables);
        readSection(SaveFormat.SECTION_JAVA, this::readJavaTable);
        var sequences = new SequenceReader(input, schema, objects);
        readSection(
                SaveFormat.SECTION_OBJECTS,
                () -> new ObjectReader(input, schema, table, objects, sequences, modules.size(), budget)
                        .withIdentities(identities)
                        .read(sink));
        readSection(
                SaveFormat.SECTION_ROOTS,
                () -> new RootReader(input, schema, objects, sequences).read(modules, hostVariables, sink));
        readSection(SaveFormat.SECTION_GENERATOR, this::readGenerator);
        readSection(SaveFormat.SECTION_HOST_ARRAYS, () -> new HostArrayReader(input).read(sink));
        readSection(SaveFormat.SECTION_COROUTINES, () -> readCoroutines(sequences));
        objects.checkComplete();
        var trailer = bytes.length - TRAILER_LENGTH;
        if (input.position() != trailer) {
            context.enterSection("trailer");
            throw input.failure(input.position(), (trailer - input.position()) + " bytes after the last section");
        }
        sink.end();
    }

    /// Reads the section of kind `kind` with `content`, which must read it exactly (V1).
    private void readSection(int kind, Runnable content) {
        var name = SECTION_NAMES.get(kind);
        context.enterSection(name);
        var fileLimit = input.limit();
        var start = input.position();
        if (start >= fileLimit) {
            throw input.failure(start, "the save ends before the section " + name);
        }
        var found = input.readByte();
        if (found != kind) {
            throw input.failure(
                    start, "a section of kind " + found + " where " + name + " (kind " + kind + ") is expected");
        }
        var lengthOffset = input.position();
        var length = input.readVarint();
        if (length > input.remaining()) {
            throw input.failure(
                    lengthOffset, "the section has " + length + " bytes, but " + input.remaining() + " are left");
        }
        input.limitTo(input.position() + (int) length);
        outerLimit = fileLimit;
        content.run();
        input.requireEnd();
        context.enterSection(name);
        input.limitTo(fileLimit);
    }

    /// Reads the generator's state, or nothing: an empty section is the save of a VM of an engine without the
    /// built-in generator (design 5.13.3).
    private void readGenerator() {
        var offset = input.position();
        var holdsState = input.remaining() > 0;
        if (holdsState) {
            sink.generator(input.readLong());
        }
        sink.generatorSection(offset, holdsState);
    }

    private void readSchema() {
        var checked = SchemaReader.read(input, fieldlessStructs, version, (long) outerLimit - input.limit());
        schema = checked.schema();
        table = checked.table();
        sink.schema(schema);
    }

    private void readModules() {
        var count = input.readCount(MODULE_BYTES, "modules");
        var read = new ArrayList<SavedModule>(count);
        var names = new ArrayList<String>(count);
        var offsets = new int[count];
        for (var position = 0; position < count; position++) {
            offsets[position] = input.position();
            context.setPart("module", null, position);
            var name = input.readString("a module name");
            context.setModule(name);
            read.add(new SavedModule(name, readVariables()));
            names.add(name);
            context.setModule(null);
        }
        requireUnique(names, offsets, "module", "the module");
        modules = read;
        sink.modules(modules);
    }

    private List<SavedModule.Variable> readVariables() {
        var start = input.position();
        var count = input.readCount(VARIABLE_BYTES, "variables");
        var variables = new ArrayList<SavedModule.Variable>(count);
        for (var index = 0; index < count; index++) {
            context.setPart("variable", null, index);
            var name = input.readString("a variable name");
            var mutable = input.readFlag("a var");
            variables.add(new SavedModule.Variable(
                    name, mutable, input.readIndex(schema.types().size(), "type")));
        }
        var repeated = IndexSort.firstRepeatedName(variables, SavedModule.Variable::name);
        if (repeated >= 0) {
            throw input.failure(
                    start,
                    "the variable " + BoundedText.quoted(variables.get(repeated).name()) + " appears twice");
        }
        return variables;
    }

    private void readHostVariables() {
        var count = input.readCount(VARIABLE_BYTES, "host variables");
        var read = new ArrayList<SavedHostVariable>(count);
        var paths = new ArrayList<String>(count);
        var offsets = new int[count];
        for (var index = 0; index < count; index++) {
            offsets[index] = input.position();
            context.setPart("host variable", null, index);
            var path = input.readString("a host variable path");
            var type = input.readIndex(schema.types().size(), "type");
            var savedOffset = input.position();
            var saved = input.readFlag("a saved");
            if (saved != table.isScriptValue(type)) {
                throw input.failure(
                        savedOffset,
                        saved
                                ? "the value of a host variable of a Java type is saved"
                                : "the value of a host variable of a script-value type is not saved");
            }
            read.add(new SavedHostVariable(path, type, saved));
            paths.add(path);
        }
        requireUnique(paths, offsets, "host variable", "the host variable");
        hostVariables = read;
        sink.hostVariables(hostVariables);
    }

    private void readJavaTable() {
        var count = input.readCount(identities == null ? JAVA_ENTRY_BYTES : IDENTITY_ENTRY_BYTES, "Java values");
        objects = new ObjectTable(input, schema, count);
        for (var index = 0; index < count; index++) {
            context.setPart("Java value", null, index);
            var offset = input.position();
            objects.defineJavaEntry(index, offset);
            var kind = input.readByte();
            switch (kind) {
                case SaveFormat.JAVA_CODEC -> {
                    var codec = input.readIndex(schema.codecs().size(), "codec");
                    var length = input.readCount(1, "bytes of a codec block");
                    sink.codecValue(index, codec, input.readBytes(length));
                }
                case SaveFormat.JAVA_ENUM -> {
                    var enumClass = input.readIndex(schema.enumClasses().size(), "enum class");
                    sink.enumConstant(index, enumClass, input.readString("an enum constant name"));
                }
                case SaveFormat.JAVA_IDENTITY -> readIdentityEntry(index, offset);
                default -> throw input.failure(offset, "unknown Java value kind " + kind);
            }
        }
    }

    private void readIdentityEntry(int index, int offset) {
        var table = identities;
        if (table == null) {
            throw input.failure(offset, "an entry of a reload's identity table, which only a reload reads");
        }
        sink.identityValue(index, table.get(input.readIndex(table.size(), "identity")));
    }

    /// Reads `COROUTINES`: in version 1, a count of 0 alone; in version 2, the clock, the tick and the entries; in
    /// version 3, the ticks per second of the clock too, after the tick.
    private void readCoroutines(SequenceReader sequences) {
        if (version == SaveFormat.VERSION_1) {
            var offset = input.position();
            var count = input.readVarint();
            if (count != 0) {
                throw input.failure(offset, count + " coroutines: format 1 saves none");
            }
            sink.coroutineClock(0, 0, 0, offset);
            return;
        }
        new CoroutineReader(input, schema, objects, sequences, version).read(modules.size(), sink);
    }

    /// Checks that `names`, whose entries start at `offsets`, are distinct.
    private void requireUnique(List<String> names, int[] offsets, String label, String what) {
        var repeated = IndexSort.firstRepeatedName(names);
        if (repeated >= 0) {
            context.setPart(label, null, repeated);
            throw input.failure(
                    offsets[repeated], what + " " + BoundedText.quoted(names.get(repeated)) + " appears twice");
        }
        context.clearPart();
    }
}
