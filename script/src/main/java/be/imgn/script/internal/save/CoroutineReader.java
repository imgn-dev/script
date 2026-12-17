package be.imgn.script.internal.save;

import be.imgn.script.InvalidSaveException;

/// Reads a save's `COROUTINES` section (milestone 10 design 6.1) and checks every entry against the description of
/// its function the file gives, which [CoroutineEntryReader] proved well formed (6.3): the clock is finite and not
/// negative, the tick in `[0, 2⁶²)`; from version 3, the ticks per second a positive `i32`, or 0 for a clock in
/// seconds, and the clock 0 for a clock in ticks; a suspended entry names a coroutine function, a saved module, one
/// of its function's states and a suspension tick at most the saved tick; its wait suits its state's form and the
/// clock; a deadline is not NaN and not negative; a tick deadline is after the suspension tick; a join names another
/// entry, an owned one an entry of the callee in a state its owner can join; its live set's values have their types,
/// and each loop counter is within its held collection; an entry
/// has at most one owner, and one with a result exactly one. The values go through the sequence reader, as roots'
/// do; the work is linear in the bytes read and the allocation in the number of entries, which `SCHEMA` bounds by
/// the bytes left.
final class CoroutineReader {

    /// The first tick a save never holds: `2⁶²`, so that no tick arithmetic overflows.
    private static final long TICK_LIMIT = 1L << 62;

    private final SaveInput input;
    private final SavedSchema schema;
    private final ObjectTable objects;
    private final SequenceReader sequences;

    /// Per entry: its status, its function entry (-1 if none), and, for a suspended one, the entry it joins (-1 if
    /// none), whether it owns it, and where its join was read.
    private final int[] statuses;

    private final int[] functions;
    private final int[] joins;
    private final boolean[] owned;
    private final int[] joinOffsets;
    private final int[] states;

    /// The format version of the save.
    private final int version;

    /// The ticks per second of the saved clock, 0 for a clock in seconds, once read.
    private int ticksPerSecond;

    CoroutineReader(SaveInput input, SavedSchema schema, ObjectTable objects, SequenceReader sequences, int version) {
        this.version = version;
        this.input = input;
        this.schema = schema;
        this.objects = objects;
        this.sequences = sequences;
        var count = schema.coroutineCount();
        this.statuses = new int[count];
        this.functions = new int[count];
        this.joins = new int[count];
        this.owned = new boolean[count];
        this.joinOffsets = new int[count];
        this.states = new int[count];
    }

    /// Reads the section into `sink`, the saved modules being `moduleCount`.
    void read(int moduleCount, SaveSink sink) {
        var clockOffset = input.position();
        var clock = Double.longBitsToDouble(input.readLong());
        if (!Double.isFinite(clock) || clock < 0) {
            throw input.failure(clockOffset, "the clock " + clock + " is not a finite, non-negative number");
        }
        var tickOffset = input.position();
        var tick = input.readLong();
        if (tick < 0 || tick >= TICK_LIMIT) {
            throw input.failure(tickOffset, "the tick " + tick + " is out of range");
        }
        if (version >= SaveFormat.VERSION) {
            var rateOffset = input.position();
            var rate = input.readVarint();
            if (rate > Integer.MAX_VALUE) {
                throw input.failure(rateOffset, "the clock's " + rate + " ticks per second are out of range");
            }
            if (rate > 0 && clock != 0) {
                throw input.failure(clockOffset, "a clock in ticks has a time of " + clock + " seconds");
            }
            ticksPerSecond = (int) rate;
        }
        sink.coroutineClock(clock, tick, ticksPerSecond, clockOffset);
        var context = input.context();
        for (var entry = 0; entry < statuses.length; entry++) {
            context.setPart("coroutine", null, entry);
            readEntry(entry, moduleCount, tick, sink);
        }
        context.clearPart();
        checkJoins();
    }

    private void readEntry(int entry, int moduleCount, long savedTick, SaveSink sink) {
        var offset = input.position();
        var status = input.readByte();
        statuses[entry] = status;
        functions[entry] = -1;
        joins[entry] = -1;
        switch (status) {
            case SaveFormat.COROUTINE_FINISHED, SaveFormat.COROUTINE_ENDED ->
                sink.coroutine(entry, SavedCoroutineEntry.ended(status));
            case SaveFormat.COROUTINE_SUSPENDED -> readSuspended(entry, moduleCount, savedTick, sink);
            case SaveFormat.COROUTINE_RESULT -> readResult(entry, sink);
            default -> throw input.failure(offset, "unknown coroutine status " + status);
        }
    }

    private void readSuspended(int entry, int moduleCount, long savedTick, SaveSink sink) {
        var function = readFunction();
        var coroutine = coroutineOf(function);
        var startingModule = input.readIndex(moduleCount, "module");
        var stateOffset = input.position();
        var state = input.readVarint();
        if (state > coroutine.states().size()) {
            throw input.failure(
                    stateOffset,
                    "state " + state + " does not exist: there are "
                            + coroutine.states().size());
        }
        var tickOffset = input.position();
        var suspendedTick = input.readLong();
        if (suspendedTick < 0 || suspendedTick > savedTick) {
            throw input.failure(tickOffset, "the suspension tick " + suspendedTick + " is after the saved tick");
        }
        var wait = readWait(entry, suspendedTick);
        var form = coroutine.form((int) state);
        var fits = switch (form) {
            case SaveFormat.FORM_NEXT -> wait.kind() == SaveFormat.WAIT_NEXT;
            case SaveFormat.FORM_SECONDS -> wait.kind() != SaveFormat.WAIT_JOIN;
            case SaveFormat.FORM_TICKS -> wait.kind() == SaveFormat.WAIT_NEXT || wait.kind() == SaveFormat.WAIT_TICK;
            case SaveFormat.FORM_HANDLE -> wait.kind() == SaveFormat.WAIT_JOIN && !wait.owns();
            default -> wait.kind() == SaveFormat.WAIT_JOIN && wait.owns();
        };
        if (!fits) {
            throw input.failure(wait.offset(), "the wait " + wait.kind() + " does not suit the form of state " + state);
        }
        functions[entry] = function;
        states[entry] = (int) state;
        joins[entry] = wait.joined();
        owned[entry] = wait.owns();
        sink.coroutine(
                entry,
                new SavedCoroutineEntry(
                        SaveFormat.COROUTINE_SUSPENDED,
                        function,
                        startingModule,
                        (int) state,
                        suspendedTick,
                        wait.kind(),
                        wait.deadline(),
                        wait.tickDeadline(),
                        wait.joined(),
                        wait.owns()));
        readLiveSet(entry, coroutine, (int) state, sink);
    }

    /// Reads the wait of the suspended entry `entry`, suspended at the tick `suspendedTick`: its kind, then a
    /// deadline, not NaN and not negative, on a clock in seconds; a tick after `suspendedTick`, on a clock in
    /// ticks; or the entry it joins, another one, and whether it owns it.
    private Wait readWait(int entry, long suspendedTick) {
        var offset = input.position();
        var kind = input.readByte();
        return switch (kind) {
            case SaveFormat.WAIT_NEXT -> new Wait(kind, 0, 0, -1, false, offset);
            case SaveFormat.WAIT_SECONDS -> {
                if (ticksPerSecond > 0) {
                    throw input.failure(offset, "a wait for seconds on a clock in ticks");
                }
                var deadlineOffset = input.position();
                var deadline = Double.longBitsToDouble(input.readLong());
                if (Double.isNaN(deadline) || deadline < 0) {
                    throw input.failure(deadlineOffset, "the deadline " + deadline + " is not a non-negative time");
                }
                yield new Wait(kind, deadline, 0, -1, false, offset);
            }
            case SaveFormat.WAIT_TICK -> {
                if (ticksPerSecond == 0) {
                    throw input.failure(offset, "a wait for a tick on a clock in seconds");
                }
                var deadlineOffset = input.position();
                var deadline = input.readLong();
                if (deadline <= suspendedTick) {
                    throw input.failure(
                            deadlineOffset,
                            "the tick deadline " + deadline + " is not after the suspension tick " + suspendedTick);
                }
                yield new Wait(kind, 0, deadline, -1, false, offset);
            }
            case SaveFormat.WAIT_JOIN -> {
                joinOffsets[entry] = input.position();
                var joined = input.readIndex(statuses.length, "coroutine");
                if (joined == entry) {
                    throw input.failure(joinOffsets[entry], "a coroutine joins itself");
                }
                yield new Wait(kind, 0, 0, joined, input.readFlag("an owned"), offset);
            }
            default -> throw input.failure(offset, "unknown wait " + kind);
        };
    }

    /// Reads the values of the live set of the state `state` of the suspended entry `entry`, and checks that each
    /// loop counter is in `0..length` of its held collection.
    private void readLiveSet(int entry, SavedCoroutine coroutine, int state, SaveSink sink) {
        var parameterCount = ((SavedType.Function)
                        schema.type(schema.functions().get(functions[entry]).type()))
                .parameters()
                .size();
        var liveSet = coroutine.liveSet(state, parameterCount);
        var variables = coroutine.variables();
        // The value of each loop counter and the length of each collection held, by frame variable position.
        var counters = new long[variables.size()];
        var lengths = new long[variables.size()];
        var offsets = new int[variables.size()];
        // Whether each frame variable is a collection a loop counter holds: one value of a collection type, the
        // reference to the collection or 0 for the empty constant.
        var held = new boolean[variables.size()];
        for (var variable : variables) {
            if (variable.role() != SaveFormat.ROLE_PLAIN) {
                held[variable.held()] = true;
            }
        }
        var capture = new Capture();
        for (var position : liveSet) {
            var variable = variables.get(position);
            sink.coroutineVariable(entry, position);
            offsets[position] = input.position();
            capture.reset();
            sequences.read(variable.type(), 1, new SequenceTee(sink, capture));
            counters[position] = capture.lastInt;
            if (held[position]) {
                lengths[position] = objects.lengthOf(capture.lastReference);
            }
        }
        for (var position : liveSet) {
            var variable = variables.get(position);
            if (variable.role() == SaveFormat.ROLE_PLAIN) {
                continue;
            }
            var counter = counters[position];
            if (counter < 0 || counter > lengths[variable.held()]) {
                throw input.failure(
                        offsets[position],
                        "the loop counter " + BoundedText.quoted(variable.name()) + " is " + counter
                                + ", outside its collection of " + lengths[variable.held()]);
            }
        }
    }

    private void readResult(int entry, SaveSink sink) {
        var functionOffset = input.position();
        var function = readFunction();
        var type = (SavedType.Function)
                schema.type(schema.functions().get(function).type());
        if (type.result() == SavedType.Function.NO_RESULT) {
            throw input.failure(functionOffset, "a coroutine of a function without a result holds one");
        }
        functions[entry] = function;
        sink.coroutine(
                entry,
                new SavedCoroutineEntry(
                        SaveFormat.COROUTINE_RESULT, function, -1, 0, 0, SaveFormat.WAIT_NEXT, 0, 0, -1, false));
        sink.coroutineResult(entry);
        sequences.read(type.result(), 1, sink);
    }

    /// Reads the index of a function entry, which must be a coroutine function's.
    private int readFunction() {
        var offset = input.position();
        var function = input.readIndex(schema.functions().size(), "function");
        if (schema.functions().get(function).kind() != SaveFormat.FUNCTION_COROUTINE) {
            throw input.failure(offset, "function " + function + " is no coroutine function");
        }
        return function;
    }

    private SavedCoroutine coroutineOf(int function) {
        var coroutine = schema.functions().get(function).coroutine();
        if (coroutine == null) {
            throw new IllegalStateException("a coroutine function entry without a frame");
        }
        return coroutine;
    }

    /// Checks the joins once every entry is read: an owned join names an entry of its state's callee that its
    /// owner can join (suspended or with a result, of the callee; finished, when the callee returns `()`; or
    /// cancelled); an entry has at most one owner, and one with a result exactly one.
    private void checkJoins() {
        var owners = new int[statuses.length];
        for (var entry = 0; entry < statuses.length; entry++) {
            var joined = joins[entry];
            if (joined < 0 || !owned[entry]) {
                continue;
            }
            owners[joined]++;
            if (owners[joined] > 1) {
                throw failureAt(entry, "the coroutine " + joined + " has two owners");
            }
            var callee = calleeOf(entry);
            var status = statuses[joined];
            var fits = switch (status) {
                case SaveFormat.COROUTINE_SUSPENDED, SaveFormat.COROUTINE_RESULT -> functions[joined] == callee;
                case SaveFormat.COROUTINE_FINISHED ->
                    ((SavedType.Function) schema.type(
                                            schema.functions().get(callee).type()))
                                    .result()
                            == SavedType.Function.NO_RESULT;
                default -> true;
            };
            if (!fits) {
                throw failureAt(entry, "the coroutine " + joined + " is no child the owner's state can join");
            }
        }
        for (var entry = 0; entry < statuses.length; entry++) {
            if (statuses[entry] == SaveFormat.COROUTINE_RESULT && owners[entry] != 1) {
                input.context().setPart("coroutine", null, entry);
                throw input.failure(input.position(), "the coroutine " + entry + " holds a result but has no owner");
            }
        }
        input.context().clearPart();
    }

    /// Returns the callee of the state the suspended entry `entry` is at, a `wait f(args)` state since its join is
    /// owned.
    private int calleeOf(int entry) {
        return coroutineOf(functions[entry]).states().get(states[entry] - 1).callee();
    }

    private InvalidSaveException failureAt(int entry, String message) {
        input.context().setPart("coroutine", null, entry);
        return input.failure(joinOffsets[entry], message);
    }

    /// The wait of a suspended entry as read.
    ///
    /// @param kind [SaveFormat#WAIT_NEXT], [SaveFormat#WAIT_SECONDS], [SaveFormat#WAIT_JOIN] or
    ///     [SaveFormat#WAIT_TICK]
    /// @param deadline the deadline of a wait of seconds
    /// @param tickDeadline the deadline of a wait for a tick
    /// @param joined the entry a join joins; -1 otherwise
    /// @param owns whether a join owns it
    /// @param offset where the wait starts
    private record Wait(int kind, double deadline, long tickDeadline, int joined, boolean owns, int offset) {}

    /// Keeps the last `int` value and the last reference of the one value of a frame variable: a loop counter's
    /// value, or the reference to the collection a loop holds.
    private static final class Capture implements SequenceListener {

        private long lastInt;
        private int lastReference;

        void reset() {
            lastInt = 0;
            lastReference = 0;
        }

        @Override
        public void intColumn(int[] values) {
            if (values.length > 0) {
                lastInt = values[values.length - 1];
            }
        }

        @Override
        public void referenceColumn(int[] references) {
            if (references.length > 0) {
                lastReference = references[references.length - 1];
            }
        }
    }
}
