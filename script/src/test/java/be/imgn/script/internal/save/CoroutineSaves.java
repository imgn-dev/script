package be.imgn.script.internal.save;

import be.imgn.script.Engine;
import be.imgn.script.Source;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/// Saves of a VM that ran the coroutines of [#MODULE], taken apart into their coroutine function descriptions and
/// `COROUTINES` entries, and put together again with one change: the hostile coroutine rows of [HostileSaveTest]
/// and [HostileRestoreTest] (milestone 10 design 6.3) start from what the writer writes, so that each breaks
/// exactly one rule.
final class CoroutineSaves {

    /// The module `m`: a coroutine function of each state form, one with two states of other live sets, one with
    /// a loop over a list, and a string variable, so that the schema has the types the rows put where they do not
    /// belong.
    static final String MODULE = """
            var items: List<i32> = [4, 5, 6];
            var label = "x";
            coroutine fn plain() {
                wait next;
            }
            coroutine fn timer() {
                wait 5.0;
            }
            coroutine fn child(n: i32) -> i32 {
                wait next;
                return n;
            }
            coroutine fn other(n: i32) -> i32 {
                wait next;
                return n;
            }
            coroutine fn owner(n: i32) {
                let r = wait child(n);
                print(r);
            }
            coroutine fn watcher(c: Coroutine) {
                wait c;
            }
            coroutine fn walk() {
                for x in items {
                    wait next;
                }
            }
            coroutine fn twice(n: i32) {
                wait next;
                let k = n + 1;
                wait next;
                print(k);
            }
            """;

    /// What each test starts in the module: one coroutine of each function, two owners and a watcher.
    static final List<String> STARTS = List.of(
            "start plain();",
            "start timer();",
            "start owner(7);",
            "start owner(8);",
            "start watcher(start other(2));",
            "start walk();",
            "start twice(3);");

    /// The engine of the saves, which also compiles the module of a restore target.
    static final Engine ENGINE = Engine.builder().build();

    /// The ticks per second of [#TICK_ENGINE].
    static final int TICKS_PER_SECOND = 60;

    /// The module `t` of the saves of a clock in ticks: a wait of ticks, a wait of seconds and a `wait next`.
    static final String TICK_MODULE = """
            coroutine fn counted() {
                wait 5 ticks;
            }
            coroutine fn timed() {
                wait 0.5;
            }
            coroutine fn stepped() {
                wait next;
            }
            """;

    /// The engine of the saves of a clock in ticks.
    static final Engine TICK_ENGINE =
            Engine.builder().ticksPerSecond(TICKS_PER_SECOND).build();

    private static final int HEADER_LENGTH = 12;

    private static final int VARINT_PAYLOAD = 0x7F;

    private static final int VARINT_MORE = 0x80;

    private static final int VARINT_BITS = 7;

    private static final int BYTE_MASK = 0xFF;

    private CoroutineSaves() {}

    /// Returns the save of a VM that loaded [#MODULE] as `m` and ran each of [#STARTS] in its scope, taken apart.
    static Parts parts() {
        var vm = ENGINE.newVm(_ -> {});
        vm.load(Source.of("m.script", MODULE));
        for (var line : STARTS) {
            vm.console("m", line);
        }
        return Parts.of(vm.save());
    }

    /// Returns the save of a VM of [#TICK_ENGINE] that loaded [#TICK_MODULE] as `t`, started each of its
    /// coroutines and ran 3 ticks, taken apart.
    static Parts tickParts() {
        var vm = TICK_ENGINE.newVm(_ -> {});
        vm.load(Source.of("t.script", TICK_MODULE));
        vm.console("t", "start counted(); start timed(); start stepped();");
        vm.advanceTicks(3);
        return Parts.of(vm.save());
    }

    /// Returns `save`, a save of format 3 whose clock counts seconds, as format 2 writes it: without the ticks per
    /// second of its clock.
    static byte[] asFormat2(byte[] save) {
        var file = SaveFileBuilder.of(save);
        var section = file.section(SaveFormat.SECTION_COROUTINES);
        var rate = Long.BYTES * 2;
        var bytes = new SaveBytes()
                .raw(Arrays.copyOfRange(section, 0, rate))
                .raw(Arrays.copyOfRange(section, rate + 1, section.length));
        return file.version(SaveFormat.VERSION_2)
                .section(SaveFormat.SECTION_COROUTINES, bytes)
                .build();
    }

    /// The source of [#MODULE], as a restore target compiles it.
    static Source source() {
        return Source.of("m.script", MODULE);
    }

    /// The bytes of one `i32` value.
    static byte[] i32(int value) {
        return new SaveBytes().i32(value).toByteArray();
    }

    private static int varintLength(int value) {
        var length = 1;
        for (var remaining = value >>> VARINT_BITS; remaining != 0; remaining >>>= VARINT_BITS) {
            length++;
        }
        return length;
    }

    /// A save taken apart: its sections, its schema as the reader gives it, the description of each coroutine
    /// function by name, and its `COROUTINES` clock, tick, ticks per second and entries.
    record Parts(
            SaveFileBuilder file,
            SavedSchema schema,
            Map<String, Integer> functions,
            Map<String, Description> descriptions,
            long clockBits,
            long tick,
            long ticksPerSecond,
            List<Entry> entries) {

        static Parts of(byte[] save) {
            var sink = new SchemaSink();
            SaveDecoder.decode(save, sink);
            var schema = Objects.requireNonNull(sink.schema);
            var file = SaveFileBuilder.of(save);
            var schemaBytes = file.section(SaveFormat.SECTION_SCHEMA);
            var base = HEADER_LENGTH + 1 + varintLength(schemaBytes.length);
            var functions = new HashMap<String, Integer>();
            var descriptions = new HashMap<String, Description>();
            for (var index = 0; index < schema.functions().size(); index++) {
                var function = schema.functions().get(index);
                var coroutine = function.coroutine();
                if (coroutine != null) {
                    functions.put(function.name(), index);
                    descriptions.put(function.name(), Description.read(schemaBytes, coroutine.offset() - base));
                }
            }
            var cursor = new Cursor(file.section(SaveFormat.SECTION_COROUTINES));
            var clockBits = cursor.i64();
            var tick = cursor.i64();
            var ticksPerSecond = cursor.varint();
            var entries = new ArrayList<Entry>();
            for (var entry = 0; entry < schema.coroutineCount(); entry++) {
                entries.add(Entry.read(cursor, schema));
            }
            return new Parts(file, schema, functions, descriptions, clockBits, tick, ticksPerSecond, entries);
        }

        /// Returns the index of the entry of the function `name`; of its `ordinal`-th one, counted from 0.
        /// Returns the index of the coroutine function `name` in the function table.
        int function(String name) {
            return Objects.requireNonNull(functions.get(name), name);
        }

        /// Returns the description of the coroutine function `name`.
        Description description(String name) {
            return Objects.requireNonNull(descriptions.get(name), name);
        }

        int entry(String name, int ordinal) {
            var function = Objects.requireNonNull(functions.get(name), name);
            var seen = 0;
            for (var index = 0; index < entries.size(); index++) {
                if (entries.get(index).function() == function && seen++ == ordinal) {
                    return index;
                }
            }
            throw new IllegalArgumentException("no entry " + ordinal + " of " + name);
        }

        int entry(String name) {
            return entry(name, 0);
        }

        /// Returns the save with the entry `index` replaced by `entry`.
        byte[] withEntry(int index, Entry entry) {
            var changed = new ArrayList<>(entries);
            changed.set(index, entry);
            return with(clockBits, tick, changed);
        }

        /// Returns the save with this clock, tick and entries.
        byte[] with(long clock, long savedTick, List<Entry> changed) {
            return with(clock, savedTick, ticksPerSecond, changed);
        }

        /// Returns the save with this clock, tick, ticks per second and entries.
        byte[] with(long clock, long savedTick, long savedTicksPerSecond, List<Entry> changed) {
            var bytes = new SaveBytes().i64(clock).i64(savedTick).varint(savedTicksPerSecond);
            for (var entry : changed) {
                entry.write(bytes);
            }
            return copy().section(SaveFormat.SECTION_COROUTINES, bytes).build();
        }

        /// Returns the save with the description of the coroutine function `name` replaced by `description`.
        byte[] withDescription(String name, Description description) {
            var old = Objects.requireNonNull(descriptions.get(name));
            var schemaBytes = file.section(SaveFormat.SECTION_SCHEMA);
            var bytes = new SaveBytes()
                    .raw(Arrays.copyOfRange(schemaBytes, 0, old.start()))
                    .append(description.bytes())
                    .raw(Arrays.copyOfRange(schemaBytes, old.end(), schemaBytes.length));
            return copy().section(SaveFormat.SECTION_SCHEMA, bytes).build();
        }

        /// Returns the save with the description of the coroutine function `name` replaced by `description` and
        /// the entries by `changed`.
        byte[] withDescriptionAndEntries(String name, Description description, List<Entry> changed) {
            var file = SaveFileBuilder.of(with(clockBits, tick, changed));
            var schemaBytes = file.section(SaveFormat.SECTION_SCHEMA);
            var old = description(name);
            var bytes = new SaveBytes()
                    .raw(Arrays.copyOfRange(schemaBytes, 0, old.start()))
                    .append(description.bytes())
                    .raw(Arrays.copyOfRange(schemaBytes, old.end(), schemaBytes.length));
            return file.section(SaveFormat.SECTION_SCHEMA, bytes).build();
        }

        /// Returns the save with the fingerprint of the coroutine function `name` changed, so that it is no
        /// function of the current code's.
        byte[] withOtherFingerprint(String name, Description description) {
            var save = withDescription(name, description);
            var changed = SaveFileBuilder.of(save);
            var schemaBytes = changed.section(SaveFormat.SECTION_SCHEMA);
            var at = description.fingerprintAt();
            schemaBytes[at] ^= 1;
            return changed.section(SaveFormat.SECTION_SCHEMA, schemaBytes).build();
        }

        /// Returns the save itself, rebuilt from its parts.
        byte[] save() {
            return copy().build();
        }

        private SaveFileBuilder copy() {
            return SaveFileBuilder.of(file.build());
        }
    }

    /// The frame description of a coroutine function entry, the bytes from `start` to `end` of `SCHEMA`.
    ///
    /// @param fingerprintAt the position in `SCHEMA` of the first byte of the entry's fingerprint
    record Description(int fingerprintAt, int start, int end, List<Variable> variables, List<State> states) {

        static Description read(byte[] schema, int offset) {
            var cursor = new Cursor(schema);
            cursor.position = offset;
            cursor.u8();
            cursor.string();
            cursor.string();
            cursor.varint();
            cursor.varint();
            var fingerprintAt = cursor.position;
            cursor.i64();
            cursor.varint();
            var start = cursor.position;
            var variables = new ArrayList<Variable>();
            var count = cursor.varint();
            for (var index = 0; index < count; index++) {
                var name = HexFormat.of().formatHex(cursor.string());
                var type = cursor.varint();
                var role = cursor.u8();
                var held = role == SaveFormat.ROLE_PLAIN ? -1 : cursor.varint();
                variables.add(new Variable(name, type, role, held));
            }
            var states = new ArrayList<State>();
            var stateCount = cursor.varint();
            for (var index = 0; index < stateCount; index++) {
                var form = cursor.u8();
                var callee = form == SaveFormat.FORM_CALL ? cursor.varint() : -1;
                var live = new ArrayList<Long>();
                var liveCount = cursor.varint();
                for (var position = 0; position < liveCount; position++) {
                    live.add(cursor.varint());
                }
                states.add(new State(form, callee, live));
            }
            return new Description(fingerprintAt, start, cursor.position, variables, states);
        }

        Description withVariable(int position, Variable variable) {
            var changed = new ArrayList<>(variables);
            changed.set(position, variable);
            return new Description(fingerprintAt, start, end, changed, states);
        }

        Description withVariables(List<Variable> changed) {
            return new Description(fingerprintAt, start, end, changed, states);
        }

        Description withState(int index, State state) {
            var changed = new ArrayList<>(states);
            changed.set(index, state);
            return new Description(fingerprintAt, start, end, variables, changed);
        }

        Description withStates(List<State> changed) {
            return new Description(fingerprintAt, start, end, variables, changed);
        }

        /// Returns the position of the first loop counter.
        int counter() {
            for (var position = 0; position < variables.size(); position++) {
                if (variables.get(position).role() != SaveFormat.ROLE_PLAIN) {
                    return position;
                }
            }
            throw new IllegalStateException("no loop counter");
        }

        SaveBytes bytes() {
            var bytes = new SaveBytes().varint(variables.size());
            for (var variable : variables) {
                bytes.hex(variable.name()).varint(variable.type()).u8(variable.role());
                if (variable.role() != SaveFormat.ROLE_PLAIN) {
                    bytes.varint(variable.held());
                }
            }
            bytes.varint(states.size());
            for (var state : states) {
                bytes.u8(state.form());
                if (state.form() == SaveFormat.FORM_CALL) {
                    bytes.varint(state.callee());
                }
                bytes.varint(state.live().size());
                for (var position : state.live()) {
                    bytes.varint(position);
                }
            }
            return bytes;
        }
    }

    /// A frame variable of a description: its name's bytes as written (a new string or a
    /// back-reference) in hexadecimal, its type, role, and held variable (-1 for a plain one).
    record Variable(String name, long type, int role, long held) {

        Variable withType(long changed) {
            return new Variable(name, changed, role, held);
        }

        Variable withRole(int changed, long heldVariable) {
            return new Variable(name, type, changed, heldVariable);
        }
    }

    /// A state of a description: its form, its callee (-1 unless `wait f()`), and its live set.
    record State(int form, long callee, List<Long> live) {}

    /// An entry of `COROUTINES` as written: a suspended one's fields and the bytes of each of its live variables'
    /// values; a result one's function and result bytes in `values`; nothing else for the others. The deadline of a
    /// wait in ticks is in `deadlineBits`, as a count of ticks.
    record Entry(
            int status,
            long function,
            long module,
            long state,
            long suspendedTick,
            int waitKind,
            long deadlineBits,
            long joined,
            int owned,
            List<byte[]> values) {

        static Entry read(Cursor cursor, SavedSchema schema) {
            var status = cursor.u8();
            return switch (status) {
                case SaveFormat.COROUTINE_SUSPENDED -> readSuspended(cursor, schema);
                case SaveFormat.COROUTINE_RESULT -> {
                    var function = cursor.varint();
                    var type = (SavedType.Function)
                            schema.type(schema.functions().get((int) function).type());
                    yield new Entry(
                            status, function, 0, 0, 0, 0, 0, 0, 0, List.of(cursor.value(schema, type.result())));
                }
                default -> new Entry(status, 0, 0, 0, 0, 0, 0, 0, 0, List.of());
            };
        }

        private static Entry readSuspended(Cursor cursor, SavedSchema schema) {
            var function = cursor.varint();
            var module = cursor.varint();
            var state = cursor.varint();
            var suspendedTick = cursor.i64();
            var wait = cursor.u8();
            var deadlineBits = 0L;
            var joined = 0L;
            var owned = 0;
            if (wait == SaveFormat.WAIT_SECONDS || wait == SaveFormat.WAIT_TICK) {
                deadlineBits = cursor.i64();
            } else if (wait == SaveFormat.WAIT_JOIN) {
                joined = cursor.varint();
                owned = cursor.u8();
            }
            var entry = schema.functions().get((int) function);
            var coroutine = Objects.requireNonNull(entry.coroutine());
            var parameters = ((SavedType.Function) schema.type(entry.type()))
                    .parameters()
                    .size();
            var values = new ArrayList<byte[]>();
            for (var position : coroutine.liveSet((int) state, parameters)) {
                values.add(
                        cursor.value(schema, coroutine.variables().get(position).type()));
            }
            return new Entry(
                    SaveFormat.COROUTINE_SUSPENDED,
                    function,
                    module,
                    state,
                    suspendedTick,
                    wait,
                    deadlineBits,
                    joined,
                    owned,
                    values);
        }

        Entry withStatus(int changed) {
            return new Entry(
                    changed, function, module, state, suspendedTick, waitKind, deadlineBits, joined, owned, values);
        }

        Entry withModule(long changed) {
            return new Entry(
                    status, function, changed, state, suspendedTick, waitKind, deadlineBits, joined, owned, values);
        }

        Entry withState(long changed) {
            return new Entry(
                    status, function, module, changed, suspendedTick, waitKind, deadlineBits, joined, owned, values);
        }

        Entry withSuspendedTick(long changed) {
            return new Entry(status, function, module, state, changed, waitKind, deadlineBits, joined, owned, values);
        }

        Entry withWait(int changed) {
            return new Entry(
                    status, function, module, state, suspendedTick, changed, deadlineBits, joined, owned, values);
        }

        /// Returns the entry with the deadline of its wait in ticks changed to `deadline`.
        Entry withTickDeadline(long deadline) {
            return new Entry(status, function, module, state, suspendedTick, waitKind, deadline, joined, owned, values);
        }

        Entry withDeadline(double deadline) {
            return new Entry(
                    status,
                    function,
                    module,
                    state,
                    suspendedTick,
                    waitKind,
                    Double.doubleToRawLongBits(deadline),
                    joined,
                    owned,
                    values);
        }

        Entry withJoin(long changedJoined, int changedOwned) {
            return new Entry(
                    status,
                    function,
                    module,
                    state,
                    suspendedTick,
                    waitKind,
                    deadlineBits,
                    changedJoined,
                    changedOwned,
                    values);
        }

        Entry withValues(List<byte[]> changed) {
            return new Entry(
                    status, function, module, state, suspendedTick, waitKind, deadlineBits, joined, owned, changed);
        }

        Entry withValue(int index, byte[] changed) {
            var all = new ArrayList<>(values);
            all.set(index, changed);
            return withValues(all);
        }

        void write(SaveBytes bytes) {
            bytes.u8(status);
            if (status == SaveFormat.COROUTINE_RESULT) {
                bytes.varint(function).raw(values.getFirst());
                return;
            }
            if (status != SaveFormat.COROUTINE_SUSPENDED) {
                return;
            }
            bytes.varint(function)
                    .varint(module)
                    .varint(state)
                    .i64(suspendedTick)
                    .u8(waitKind);
            if (waitKind == SaveFormat.WAIT_SECONDS || waitKind == SaveFormat.WAIT_TICK) {
                bytes.i64(deadlineBits);
            } else if (waitKind == SaveFormat.WAIT_JOIN) {
                bytes.varint(joined).u8(owned);
            }
            for (var value : values) {
                bytes.raw(value);
            }
        }
    }

    /// Reads the bytes of a section.
    static final class Cursor {

        private final byte[] bytes;
        private int position;

        Cursor(byte[] bytes) {
            this.bytes = bytes;
        }

        int u8() {
            return bytes[position++] & BYTE_MASK;
        }

        long varint() {
            var value = 0L;
            var shift = 0;
            int next;
            do {
                next = u8();
                value |= (long) (next & VARINT_PAYLOAD) << shift;
                shift += VARINT_BITS;
            } while ((next & VARINT_MORE) != 0);
            return value;
        }

        long i64() {
            var value = 0L;
            for (var index = 0; index < Long.BYTES; index++) {
                value |= (long) u8() << (Byte.SIZE * index);
            }
            return value;
        }

        /// Reads a string as written, a new one or a back-reference, and returns its bytes.
        byte[] string() {
            var start = position;
            var header = varint();
            if ((header & SaveFormat.STRING_NEW) != 0) {
                var units = header >>> SaveFormat.STRING_LENGTH_SHIFT;
                position += (int) ((header & SaveFormat.STRING_UTF16) != 0 ? units * 2 : units);
            }
            return Arrays.copyOfRange(bytes, start, position);
        }

        /// Reads the bytes of one value of the type `type`: 4 for an `i32`, one varint for the collections and
        /// coroutine handles the module's frames hold.
        byte[] value(SavedSchema schema, int type) {
            var start = position;
            if (schema.type(type) instanceof SavedType.Simple(var kind) && kind == SaveFormat.TYPE_I32) {
                position += Integer.BYTES;
            } else {
                varint();
            }
            return Arrays.copyOfRange(bytes, start, position);
        }
    }

    /// Keeps the schema the reader gives.
    private static final class SchemaSink implements SaveSink {

        private @Nullable SavedSchema schema;

        @Override
        public void schema(SavedSchema received) {
            schema = received;
        }

        @Override
        public void modules(List<SavedModule> modules) {
            // The rows need the schema alone.
        }
    }
}
