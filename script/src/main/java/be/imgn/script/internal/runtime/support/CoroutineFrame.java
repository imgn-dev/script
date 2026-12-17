package be.imgn.script.internal.runtime.support;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/// A coroutine's run state (milestone 10 design 4.1), which its resume method works on: the frame variables a
/// suspension spills and a resume reloads, laid out by the [CaptureLayout] of its resume slot, the state its resume
/// method goes on from, what it waits for, its status, the coroutines waiting for it, and its result. The scripts'
/// `Coroutine` handle of it is its [CoroutineHandle], which it makes and keeps in step with its status; the VM's
/// [Scheduler] holds it while it lives.
///
/// Generated code calls, as the compiler-runtime allowlist lists them: [#state()] and the slot reads in the resume
/// method's prologue; the slot stores in a suspension's spill and in the start method; [#suspendNext(int)],
/// [#suspendFor(int, float)], [#suspendTicks(int, long)] and [#join(int, CoroutineHandle, boolean)], which record a
/// wait; the `finish` methods
/// of a `return`, which store the result; and the `takeResult` methods and [#endJoin()] after a `wait f(args)`,
/// which take the result of the child it joined.
///
/// **Journal** (design 7.4). While a transaction is open, every method that changes a coroutine first has the
/// scheduler record it ([Scheduler#recordChange(CoroutineFrame)]), once per journal: a copy of its state that holds
/// its counted references once more. The slot accessors and stores are the exception: generated code calls them
/// only on a running coroutine, which [#markRunning(int)] recorded before its resume began, or on one its start
/// method has just created, inside the journal.
///
/// **Results** (design 4.6) are kept in three arrays laid out by kind, each scalar at its position among those of
/// its kind, as the return registers carry a compound value: a `finish` method takes the first scalar and reads the
/// others from the registers, a `takeResult` method returns the first and writes the others there, so the code
/// around both is a call's. A coroutine started by `start` drops its result when it finishes, since no one can take
/// it; one a `wait f(args)` started, its waiter's **owned** child, keeps it until its waiter takes it or ends.
///
/// **An ended coroutine** (design 4.1) releases what it holds: its slot arrays are swapped for empty ones its
/// scheduler shares, its result arrays go unless it holds a result its owner can still take, and its waiters, the
/// coroutine it joined and its owned child are forgotten. Its handle drops it at its end, or once its owner took
/// or released the result it held, so a handle that outlives it keeps only the handle's 24 bytes of heap, which
/// the VM size does not count: a handle is not counted, and the 8 bytes of each place that holds one stand for it.
///
/// Used on the VM's thread only. No static initialiser, no lambda, no string concatenation, as everywhere in this
/// package.
public final class CoroutineFrame {

    /// What the resume method returns when the coroutine suspended.
    public static final int SUSPENDED = 0;

    /// What the resume method returns when the coroutine's body returned.
    public static final int FINISHED = 1;

    /// The waits of a suspended coroutine: the next tick, a deadline of the clock in seconds, the end of the
    /// coroutine it joined ([#awaited]), or a deadline of a clock in ticks.
    public static final int WAIT_NEXT = 0;

    public static final int WAIT_DEADLINE = 1;
    public static final int WAIT_JOIN = 2;
    public static final int WAIT_TICK = 3;

    /// The statuses of a coroutine: running (in a resume, or its start), suspended, or ended: finished, cancelled
    /// or trapped.
    static final int RUNNING = 0;

    static final int WAITING = 1;
    static final int FINISHED_STATUS = 2;
    static final int CANCELLED = 3;
    static final int TRAPPED = 4;

    /// The kind of the first scalar of a result, which the return registers do not carry.
    private static final int FIRST_INT = 0;

    private static final int FIRST_FLOAT = 1;
    private static final int FIRST_REFERENCE = 2;
    private static final int FIRST_LONG = 3;

    /// The waiters a list holds before its first purge of cancelled ones.
    private static final int FIRST_PURGE = 8;

    private final Scheduler scheduler;

    /// Its handle, which it keeps in step with its status ([#syncHandle()]).
    private final CoroutineHandle handle;

    /// The resume slot of its coroutine function, whose target is the resume method (design 4.1).
    private final FunctionSlot resumeSlot;

    /// The index of the module whose code started it (design 7.2), whose count of live coroutines it is in.
    private final int startingModule;

    /// The bytes it adds to the VM's size while it lives, set again once its result's scalars are known.
    private long bytes;

    /// Its frame slots, by kind; once it ended, the empty arrays its scheduler shares.
    private int[] ints;

    private float[] floats;
    private long[] longs;
    private @Nullable Object[] references;

    /// Its result, by kind, `null` for a kind its result has no scalar of (design 4.6), and for every kind once it
    /// ended without a result its owner can take, or once its owner took it.
    private int @Nullable [] resultInts;

    private float @Nullable [] resultFloats;
    private long @Nullable [] resultLongs;
    private @Nullable Object @Nullable [] resultReferences;

    /// Whether it keeps its result when it finishes: a waiter's owned child, which `wait f(args)` started, until
    /// its owner ends ([#disown()]).
    private boolean keepsResult;

    /// Whether it holds a result its owner has not taken: it finished, keeping its result.
    private boolean holdsResult;

    /// The state its resume method goes on from: 0 before its first run, then the state of its last suspension.
    private int state;

    private int status = RUNNING;

    /// Whether it was cancelled while it ran: it ends as cancelled at its next suspension or return.
    private boolean cancelRequested;

    /// What it waits for while suspended: [#WAIT_NEXT], [#WAIT_DEADLINE], [#WAIT_JOIN] or [#WAIT_TICK].
    private int waitKind;

    /// The clock at which a wait with a deadline resumes.
    private double deadline;

    /// The tick at which a wait with a tick deadline resumes, [TickClock#NEVER] for never.
    private long tickDeadline;

    /// The tick during which it last suspended.
    private long suspendedTick;

    /// The coroutine it joined (design 4.5), from the join until it resumes after its end, or, for its owned child,
    /// until it takes the child's result; `null` otherwise.
    private @Nullable CoroutineHandle awaited;

    /// Whether it owns [#awaited]: the child its pending `wait f(args)` started.
    private boolean ownsAwaited;

    /// The coroutines that joined it, in the order they joined, the first [#waiterCount] of them; cancelled ones
    /// stay until a purge or its end (design 3.3). `null` until the first join.
    private @Nullable CoroutineFrame @Nullable [] waiters;

    private int waiterCount;

    /// The number of waiters at which the next join purges the cancelled ones.
    private int purgeAt = FIRST_PURGE;

    /// Its start sequence number, given when it joins the scheduler's list (design 4.1).
    private long sequence = -1;

    /// The depth of the VM's pin stack when its current run began, which the borrow checker compares with the
    /// depth at each suspension ([BorrowChecks#checkSuspension(CoroutineFrame, int)]).
    private int pinDepthAtRun;

    /// The mark of the last scheduler journal that recorded it or was open when it was created, 0 for none: a
    /// journal records it at most once (design 7.4).
    private long journalMark;

    /// Creates a coroutine without a result, which [#withResult(int, int, int, int)] then gives one.
    CoroutineFrame(Scheduler scheduler, FunctionSlot resumeSlot, int startingModule, boolean keepsResult) {
        this.scheduler = scheduler;
        this.resumeSlot = resumeSlot;
        this.startingModule = startingModule;
        this.keepsResult = keepsResult;
        handle = new CoroutineHandle(resumeSlot, this);
        var layout = resumeSlot.layout();
        bytes = bytesOf(layout, 0, 0, 0, 0);
        ints = new int[layout.intCount()];
        floats = new float[layout.floatCount()];
        longs = new long[layout.longCount()];
        references = new Object[layout.referenceCount()];
    }

    /// Creates the record a journal keeps of `source` (design 7.4): a coroutine of the same function whose state is
    /// a copy of its own, the arrays copied.
    private CoroutineFrame(CoroutineFrame source) {
        scheduler = source.scheduler;
        handle = source.handle;
        resumeSlot = source.resumeSlot;
        startingModule = source.startingModule;
        bytes = source.bytes;
        // Replaced by copies below: the record must not share an array the coroutine goes on changing.
        ints = source.ints;
        floats = source.floats;
        longs = source.longs;
        references = source.references;
        copyStateOf(source);
    }

    /// Gives it, right after its creation, a result of `resultIntCount`, `resultFloatCount`, `resultLongCount` and
    /// `resultReferenceCount` scalars of each kind, and returns it.
    CoroutineFrame withResult(int resultIntCount, int resultFloatCount, int resultLongCount, int resultReferenceCount) {
        bytes = bytesOf(resumeSlot.layout(), resultIntCount, resultFloatCount, resultLongCount, resultReferenceCount);
        resultInts = resultIntCount == 0 ? null : new int[resultIntCount];
        resultFloats = resultFloatCount == 0 ? null : new float[resultFloatCount];
        resultLongs = resultLongCount == 0 ? null : new long[resultLongCount];
        resultReferences = resultReferenceCount == 0 ? null : new Object[resultReferenceCount];
        return this;
    }

    /// Returns the state its resume method goes on from.
    public int state() {
        return state;
    }

    /// Returns its `int` frame slot `slot`.
    public int intSlot(int slot) {
        return ints[slot];
    }

    /// Returns its `float` frame slot `slot`.
    public float floatSlot(int slot) {
        return floats[slot];
    }

    /// Returns its `long` frame slot `slot`.
    public long longSlot(int slot) {
        return longs[slot];
    }

    /// Returns its reference frame slot `slot`, and clears the slot: a running coroutine's references are in its
    /// resume method's locals (design 4.3).
    public @Nullable Object referenceSlot(int slot) {
        var value = references[slot];
        references[slot] = null;
        return value;
    }

    /// Stores `value` into its `int` frame slot `slot`.
    public void storeInt(int slot, int value) {
        ints[slot] = value;
    }

    /// Stores `value` into its `float` frame slot `slot`.
    public void storeFloat(int slot, float value) {
        floats[slot] = value;
    }

    /// Stores `value` into its `long` frame slot `slot`.
    public void storeLong(int slot, long value) {
        longs[slot] = value;
    }

    /// Stores `value` into its reference frame slot `slot`.
    public void storeReference(int slot, @Nullable Object value) {
        references[slot] = value;
    }

    /// Records the suspension of state `suspendedState` until the next tick (`wait next`), and returns
    /// [#SUSPENDED], which the resume method returns.
    public int suspendNext(int suspendedState) {
        suspend(suspendedState, WAIT_NEXT, 0);
        return SUSPENDED;
    }

    /// Records the suspension of state `suspendedState` for `seconds` of the clock (`wait seconds`), and returns
    /// [#SUSPENDED], which the resume method returns: `0.0`, a negative value and NaN wait for the next tick, as
    /// `wait next` does; `+∞` never resumes. On a clock in ticks, the wait lasts the ticks
    /// [TickClock#ticksOf(float, int)] gives.
    public int suspendFor(int suspendedState, float seconds) {
        var ticksPerSecond = scheduler.ticksPerSecond();
        if (ticksPerSecond > 0) {
            return suspendTicks(suspendedState, TickClock.ticksOf(seconds, ticksPerSecond));
        }
        if (seconds > 0) {
            suspend(suspendedState, WAIT_DEADLINE, scheduler.clock() + seconds);
        } else {
            suspend(suspendedState, WAIT_NEXT, 0);
        }
        return SUSPENDED;
    }

    /// Records the suspension of state `suspendedState` for `ticks` ticks of a clock in ticks (`wait n ticks`),
    /// and returns [#SUSPENDED], which the resume method returns: it resumes at the tick `ticks` after the last
    /// one, that is the one running or, between ticks, the last one run; 0 and a negative count wait for the next
    /// tick, as `wait next` does.
    public int suspendTicks(int suspendedState, long ticks) {
        if (ticks > 0) {
            suspend(suspendedState, WAIT_TICK, 0);
            tickDeadline = TickClock.deadline(suspendedTick, ticks);
        } else {
            suspend(suspendedState, WAIT_NEXT, 0);
        }
        return SUSPENDED;
    }

    /// Joins `coroutine` at state `suspendedState` (`wait handle;` or, `owned`, `wait f(args)` on the child it
    /// started, design 4.5), and returns whether this coroutine goes on at once: `coroutine` has finished, its
    /// owned child's result to be taken next. Otherwise it suspends until `coroutine` ends, and the resume method
    /// spills and returns [#SUSPENDED]: when `coroutine` ended without finishing, or this coroutine was cancelled
    /// while it ran, it is flagged, so that the scheduler ends it as cancelled at once.
    ///
    /// @throws be.imgn.script.ScriptTrap `invalid argument`, if `coroutine` is this one's handle
    public boolean join(int suspendedState, CoroutineHandle coroutine, boolean owned) {
        if (coroutine == handle) {
            throw Traps.invalidArgument();
        }
        recordChange();
        var ended = coroutine.done();
        if (owned || !ended) {
            awaited = coroutine;
            ownsAwaited = owned;
        }
        if (ended && !cancelRequested) {
            if (coroutine.isFinished()) {
                return true;
            }
            cancelRequested = true;
        }
        suspend(suspendedState, WAIT_JOIN, 0);
        var joined = coroutine.frame();
        if (!ended && !cancelRequested && joined != null) {
            joined.addWaiter(this);
        }
        return false;
    }

    private void suspend(int suspendedState, int kind, double resumesAt) {
        recordChange();
        state = suspendedState;
        waitKind = kind;
        deadline = resumesAt;
        suspendedTick = scheduler.ticks();
        status = WAITING;
    }

    /// Stores `first`, the first scalar of its result, an `int`, and the others from the VM's return registers,
    /// as a `return` of the value would return it (design 4.6).
    public void finishInt(int first) {
        storeResult(first, 0, 0, null, FIRST_INT);
    }

    /// Stores `first`, the first scalar of its result, a `float`, and the others from the VM's return registers.
    public void finishFloat(float first) {
        storeResult(0, first, 0, null, FIRST_FLOAT);
    }

    /// Stores `first`, the first scalar of its result, a `long`, and the others from the VM's return registers.
    public void finishLong(long first) {
        storeResult(0, 0, first, null, FIRST_LONG);
    }

    /// Stores `first`, the first scalar of its result, a reference, which it owns from now on, and the others from
    /// the VM's return registers.
    public void finishReference(@Nullable Object first) {
        storeResult(0, 0, 0, first, FIRST_REFERENCE);
    }

    private void storeResult(
            int firstInt, float firstFloat, long firstLong, @Nullable Object firstReference, int first) {
        recordChange();
        var registers = scheduler.registers();
        storeInts(registers, first == FIRST_INT, firstInt);
        storeFloats(registers, first == FIRST_FLOAT, firstFloat);
        storeLongs(registers, first == FIRST_LONG, firstLong);
        storeReferences(registers, first == FIRST_REFERENCE, firstReference);
    }

    /// Stores the `int` scalars of its result: `firstValue` first if `first`, the first scalar being an `int`, and
    /// the others from `registers`.
    private void storeInts(ReturnRegisters registers, boolean first, int firstValue) {
        var values = resultInts;
        if (values == null) {
            return;
        }
        var offset = first ? 1 : 0;
        for (var index = offset; index < values.length; index++) {
            values[index] = registers.getInt(index - offset);
        }
        if (first) {
            values[0] = firstValue;
        }
    }

    /// Stores the `float` scalars of its result, as [#storeInts] does the `int` ones.
    private void storeFloats(ReturnRegisters registers, boolean first, float firstValue) {
        var values = resultFloats;
        if (values == null) {
            return;
        }
        var offset = first ? 1 : 0;
        for (var index = offset; index < values.length; index++) {
            values[index] = registers.getFloat(index - offset);
        }
        if (first) {
            values[0] = firstValue;
        }
    }

    /// Stores the `long` scalars of its result, as [#storeInts] does the `int` ones.
    private void storeLongs(ReturnRegisters registers, boolean first, long firstValue) {
        var values = resultLongs;
        if (values == null) {
            return;
        }
        var offset = first ? 1 : 0;
        for (var index = offset; index < values.length; index++) {
            values[index] = registers.getLong(index - offset);
        }
        if (first) {
            values[0] = firstValue;
        }
    }

    /// Stores the reference scalars of its result, as [#storeInts] does the `int` ones: it owns them from now on.
    private void storeReferences(ReturnRegisters registers, boolean first, @Nullable Object firstValue) {
        var values = resultReferences;
        if (values == null) {
            return;
        }
        var offset = first ? 1 : 0;
        for (var index = offset; index < values.length; index++) {
            values[index] = registers.takeReference(index - offset);
        }
        if (first) {
            values[0] = firstValue;
        }
    }

    /// Takes the result of the child its `wait f(args)` joined, whose first scalar is an `int`: returns it, and
    /// writes the others into the VM's return registers, as a call returning the value would; then ends the join
    /// ([#endJoin()]).
    public int takeResultInt() {
        var child = requireOwnedChild();
        var values = child.resultInts;
        var first = values == null ? 0 : values[0];
        child.writeResultRegisters(FIRST_INT);
        endJoin();
        return first;
    }

    /// Takes the result of the child its `wait f(args)` joined, whose first scalar is a `float`, as
    /// [#takeResultInt()] does.
    public float takeResultFloat() {
        var child = requireOwnedChild();
        var values = child.resultFloats;
        var first = values == null ? 0 : values[0];
        child.writeResultRegisters(FIRST_FLOAT);
        endJoin();
        return first;
    }

    /// Takes the result of the child its `wait f(args)` joined, whose first scalar is a `long`, as
    /// [#takeResultInt()] does.
    public long takeResultLong() {
        var child = requireOwnedChild();
        var values = child.resultLongs;
        var first = values == null ? 0 : values[0];
        child.writeResultRegisters(FIRST_LONG);
        endJoin();
        return first;
    }

    /// Takes the result of the child its `wait f(args)` joined, whose first scalar is a reference, which the
    /// caller owns from now on, as [#takeResultInt()] does.
    public @Nullable Object takeResultReference() {
        var child = requireOwnedChild();
        child.recordChange();
        var values = child.resultReferences;
        Object first = null;
        if (values != null) {
            first = values[0];
            values[0] = null;
        }
        child.writeResultRegisters(FIRST_REFERENCE);
        endJoin();
        return first;
    }

    private CoroutineFrame requireOwnedChild() {
        var child = ownedChild();
        if (child == null) {
            throw new IllegalStateException("no child joined");
        }
        return child;
    }

    /// Writes the scalars of its result but the first, of the kind `first`, into the VM's return registers, the
    /// references moved there, and forgets the result.
    private void writeResultRegisters(int first) {
        recordChange();
        var registers = scheduler.registers();
        var intValues = resultInts;
        if (intValues != null) {
            var offset = first == FIRST_INT ? 1 : 0;
            for (var index = offset; index < intValues.length; index++) {
                registers.setInt(index - offset, intValues[index]);
            }
        }
        var floatValues = resultFloats;
        if (floatValues != null) {
            var offset = first == FIRST_FLOAT ? 1 : 0;
            for (var index = offset; index < floatValues.length; index++) {
                registers.setFloat(index - offset, floatValues[index]);
            }
        }
        writeLongRegisters(registers, first);
        var referenceValues = resultReferences;
        if (referenceValues != null) {
            var offset = first == FIRST_REFERENCE ? 1 : 0;
            for (var index = offset; index < referenceValues.length; index++) {
                registers.setReference(index - offset, referenceValues[index]);
                referenceValues[index] = null;
            }
        }
        forgetResult();
    }

    /// Writes the `long` scalars of its result into `registers`, but the first if it is of the kind `first`.
    private void writeLongRegisters(ReturnRegisters registers, int first) {
        var longValues = resultLongs;
        if (longValues != null) {
            var offset = first == FIRST_LONG ? 1 : 0;
            for (var index = offset; index < longValues.length; index++) {
                registers.setLong(index - offset, longValues[index]);
            }
        }
    }

    /// Ends the join of its `wait f(args)` once it goes on: the result of the child it joined, if it was not taken,
    /// is released, and the child forgotten (design 4.6).
    public void endJoin() {
        recordChange();
        var child = ownedChild();
        awaited = null;
        ownsAwaited = false;
        if (child != null) {
            child.releaseResult();
        }
    }

    /// Releases what is left of its result, which ended: its counted references lose a holder, and its arrays go.
    void releaseResult() {
        recordChange();
        var referenceValues = resultReferences;
        forgetResult();
        if (referenceValues != null) {
            Counted.releaseAll(referenceValues);
        }
    }

    /// Stops holding its result and drops its arrays: a held result's scalars leave the VM's size (design 7.2).
    private void forgetResult() {
        var held = holdsResult ? resultBytes() : 0;
        holdsResult = false;
        dropResult();
        syncHandle();
        scheduler.resultReleased(held);
    }

    /// Makes it drop its result when it finishes, its owner having ended: no one can take it any more.
    void disown() {
        recordChange();
        keepsResult = false;
    }

    /// Returns whether it keeps its result when it finishes.
    boolean keepsResult() {
        return keepsResult;
    }

    /// Returns the bytes its result's scalars add to the VM's size while it holds them (design 7.2): 0 once its
    /// arrays went.
    long resultBytes() {
        var intValues = resultInts;
        var floatValues = resultFloats;
        var longValues = resultLongs;
        var referenceValues = resultReferences;
        return (intValues == null ? 0L : (long) Meter.INT_BYTES * intValues.length)
                + (floatValues == null ? 0L : (long) Meter.FLOAT_BYTES * floatValues.length)
                + (longValues == null ? 0L : (long) Meter.LONG_BYTES * longValues.length)
                + (referenceValues == null ? 0L : (long) Meter.REFERENCE_BYTES * referenceValues.length);
    }

    /// Drops its result arrays, which it no longer needs: it ended, and holds no result its owner can take.
    private void dropResult() {
        resultInts = null;
        resultFloats = null;
        resultLongs = null;
        resultReferences = null;
    }

    /// Swaps its slot arrays for the empty ones its scheduler shares: it ended, and no code reads its slots.
    private void dropSlots() {
        ints = scheduler.noInts();
        floats = scheduler.noFloats();
        longs = scheduler.noLongs();
        references = scheduler.noReferences();
    }

    /// Returns whether it has ended: finished, cancelled or trapped (`c.done`).
    public boolean done() {
        return status >= FINISHED_STATUS;
    }

    /// Ends it if it has not ended ([CoroutineHandle#cancel()]).
    void cancel() {
        scheduler.cancel(this);
    }

    /// Adds to `held` the counted references its frame slots hold while it is suspended, and those of the result
    /// its finished owned child holds, frozen copies left out ([Scheduler#heldReferences()]).
    void addHeldReferences(List<Object> held) {
        if (status != WAITING) {
            return;
        }
        var layout = resumeSlot.layout();
        for (var index = 0; index < layout.countedReferenceCount(); index++) {
            addCounted(held, references[layout.countedReference(index)]);
        }
        var child = ownedChild();
        if (child != null && child.holdsResult) {
            var childReferences = child.resultReferences;
            if (childReferences != null) {
                for (var reference : childReferences) {
                    addCounted(held, reference);
                }
            }
        }
    }

    private static void addCounted(List<Object> held, @Nullable Object reference) {
        if (reference instanceof Counted counted && !counted.isFrozen()) {
            held.add(counted);
        }
    }

    /// Returns its resume slot.
    public FunctionSlot resumeSlot() {
        return resumeSlot;
    }

    /// Returns the index of the module whose code started it.
    public int startingModule() {
        return startingModule;
    }

    /// Returns the bytes it adds to the VM's size while it lives (design 7.2): [#bytesOf] of its layout and result.
    public long bytes() {
        return bytes;
    }

    /// Returns the bytes a frame of `layout` whose result has `resultInts`, `resultFloats`, `resultLongs` and
    /// `resultReferences` scalars of each kind adds to the VM's size, and charges the allocation budget for
    /// (design 7.2): [Meter#FRAME_BYTES], its slots and its result's scalars.
    static long bytesOf(CaptureLayout layout, int resultInts, int resultFloats, int resultLongs, int resultReferences) {
        return Meter.FRAME_BYTES
                + (long) Meter.INT_BYTES * (layout.intCount() + resultInts)
                + (long) Meter.FLOAT_BYTES * (layout.floatCount() + resultFloats)
                + (long) Meter.LONG_BYTES * (layout.longCount() + resultLongs)
                + (long) Meter.REFERENCE_BYTES * (layout.referenceCount() + resultReferences);
    }

    int status() {
        return status;
    }

    /// Records that a run of it begins, the VM's pin stack at the depth `pinDepth`.
    void markRunning(int pinDepth) {
        recordChange();
        status = RUNNING;
        pinDepthAtRun = pinDepth;
    }

    int pinDepthAtRun() {
        return pinDepthAtRun;
    }

    /// Returns the depth of the VM's pin stack now.
    int pinStackDepth() {
        return scheduler.pinStack().depth();
    }

    boolean cancelRequested() {
        return cancelRequested;
    }

    void requestCancel() {
        recordChange();
        cancelRequested = true;
    }

    long sequence() {
        return sequence;
    }

    void setSequence(long startSequence) {
        recordChange();
        sequence = startSequence;
    }

    /// Returns the coroutine it joined, `null` if none.
    @Nullable
    CoroutineHandle awaited() {
        return awaited;
    }

    /// Returns whether it waits for the end of a coroutine that has ended: a satisfied join, or the join of a
    /// coroutine that ended without finishing, whose cascade an `Error` cut short (design 3.3).
    boolean joinsEnded() {
        var joined = awaited;
        return status == WAITING && waitKind == WAIT_JOIN && joined != null && joined.done();
    }

    /// Returns whether it is ready at the tick `currentTick`, whose clock is `clock`: suspended at an earlier tick
    /// and past its deadline if it has one, or joined to a coroutine that has ended.
    boolean readyAt(long currentTick, double clock) {
        if (status != WAITING) {
            return false;
        }
        return switch (waitKind) {
            case WAIT_NEXT -> suspendedTick < currentTick;
            case WAIT_DEADLINE -> suspendedTick < currentTick && deadline <= clock;
            case WAIT_TICK -> suspendedTick < currentTick && tickDeadline <= currentTick;
            default -> joinsEnded();
        };
    }

    /// Forgets the coroutine it joined without owning it, which ended: what a resume after a `wait handle;` needs.
    void forgetJoin() {
        recordChange();
        if (!ownsAwaited) {
            awaited = null;
        }
    }

    /// Returns its handle.
    public CoroutineHandle handle() {
        return handle;
    }

    /// Adds `waiter` to its waiters, first purging the cancelled ones when the list reached the size at which it
    /// purges: so it holds at most about twice its live waiters (design 3.3).
    private void addWaiter(CoroutineFrame waiter) {
        recordChange();
        var listed = waiters;
        if (waiterCount == purgeAt && listed != null) {
            var kept = 0;
            for (var index = 0; index < waiterCount; index++) {
                var candidate = listed[index];
                if (candidate != null && !candidate.done()) {
                    listed[kept++] = candidate;
                }
            }
            for (var index = kept; index < waiterCount; index++) {
                listed[index] = null;
            }
            waiterCount = kept;
            purgeAt = Math.max(FIRST_PURGE, 2 * kept);
        }
        if (listed == null) {
            listed = new CoroutineFrame[FIRST_PURGE];
            waiters = listed;
        } else if (waiterCount == listed.length) {
            var grown = new CoroutineFrame[2 * listed.length];
            System.arraycopy(listed, 0, grown, 0, waiterCount);
            listed = grown;
            waiters = listed;
        }
        listed[waiterCount++] = waiter;
    }

    /// Returns its waiters that have not ended, in the order they joined, and forgets them all, which its end does:
    /// an array holding exactly them, `null` for none.
    CoroutineFrame @Nullable [] takeLiveWaiters() {
        recordChange();
        var listed = waiters;
        waiters = null;
        var count = waiterCount;
        waiterCount = 0;
        purgeAt = FIRST_PURGE;
        if (listed == null) {
            return null;
        }
        var live = 0;
        for (var index = 0; index < count; index++) {
            var waiter = listed[index];
            if (waiter != null && !waiter.done() && waiter.awaited == handle) {
                live++;
            }
        }
        if (live == 0) {
            return null;
        }
        var result = new CoroutineFrame[live];
        var next = 0;
        for (var index = 0; index < count; index++) {
            var waiter = listed[index];
            if (waiter != null && !waiter.done() && waiter.awaited == handle) {
                result[next++] = waiter;
            }
        }
        return result;
    }

    /// Returns how many waiters it lists, cancelled ones included; for the checks of tests.
    int listedWaiters() {
        return waiterCount;
    }

    /// Returns the length of its slot arrays together: 0 once it ended; for the checks of tests.
    public int slotArraysLength() {
        return ints.length + floats.length + longs.length + references.length;
    }

    /// Returns whether it has result arrays: for the checks of tests.
    public boolean hasResultArrays() {
        return resultInts != null || resultFloats != null || resultLongs != null || resultReferences != null;
    }

    /// Returns whether it holds a list of waiters, which an ended coroutine never does: for the checks of tests.
    public boolean holdsWaiterList() {
        return waiters != null;
    }

    /// Returns the values its reference slots and its result's reference scalars hold, `null`s left out: for the
    /// checks of tests.
    public List<Object> referencedValues() {
        var found = new ArrayList<Object>();
        for (var value : references) {
            if (value != null) {
                found.add(value);
            }
        }
        var result = resultReferences;
        if (result != null) {
            for (var value : result) {
                if (value != null) {
                    found.add(value);
                }
            }
        }
        return found;
    }

    /// Marks it ended with the status `endStatus`, the first step of its end (design 3.3): from now on it is done,
    /// and holds a result it finished with if it [keeps it][#keepsResult]. The scheduler then takes its waiters and
    /// its owned child ([#takeLiveWaiters()], [#detach()]) and has it release its frame ([#releaseFrame()]), steps
    /// it repeats after a throwable until they are all done.
    void markEnded(int endStatus) {
        recordChange();
        status = endStatus;
        holdsResult = keepsResult && endStatus == FINISHED_STATUS;
        syncHandle();
    }

    /// Releases what it holds once it is marked ended: the counted references among its frame variables, which a
    /// suspended frame holds (design 4.3), and its result unless it holds it; its slot arrays are swapped for
    /// shared empty ones, so that a handle that outlives it keeps none, and its result arrays go unless it holds
    /// its result. Its arrays go before anything is released, so that a throwable a release lets out leaves it
    /// without them, and a second call finds nothing left to release.
    void releaseFrame() {
        recordChange();
        var held = references;
        dropSlots();
        var result = holdsResult ? null : resultReferences;
        if (!holdsResult) {
            dropResult();
        }
        try {
            Counted.releaseAll(held);
        } finally {
            if (result != null) {
                Counted.releaseAll(result);
            }
        }
    }

    /// Returns the frame of its owned child: the coroutine its pending `wait f(args)` started, `null` if none, or
    /// if the child ended keeping no frame.
    @Nullable
    CoroutineFrame ownedChild() {
        var child = awaited;
        return ownsAwaited && child != null ? child.frame() : null;
    }

    /// Forgets the coroutine it joined, as it ends, and returns its owned child, if it had one, which the end's
    /// cascade cancels or whose result it releases; `null` otherwise.
    @Nullable
    CoroutineFrame detach() {
        recordChange();
        var child = ownedChild();
        awaited = null;
        ownsAwaited = false;
        return child;
    }

    /// Brings its handle in step with its status: ended or not, and holding this frame while it lives or holds a
    /// result its owner can take.
    private void syncHandle() {
        var ended = status >= FINISHED_STATUS;
        handle.set(ended ? status : RUNNING, !ended || holdsResult ? this : null);
    }

    /// Has the scheduler record it in its journal before a change, if one is open (design 7.4).
    private void recordChange() {
        scheduler.recordChange(this);
    }

    long journalMark() {
        return journalMark;
    }

    void setJournalMark(long mark) {
        journalMark = mark;
    }

    /// Returns a record of it for a journal (design 7.4): a coroutine of the same function whose state is a copy
    /// of its own and which holds the counted references of its slots and result once more, so that a change made
    /// in place meanwhile copies them first (milestone 8 design TX5).
    CoroutineFrame recorded() {
        var record = new CoroutineFrame(this);
        holdAll(record.references);
        var resultValues = record.resultReferences;
        if (resultValues != null) {
            holdAll(resultValues);
        }
        return record;
    }

    /// Writes back `record`, which [#recorded()] made of it (design 7.4): first releases what it holds now, or
    /// only drops it unless `release`, the counts being recounted after; then takes the record's state, whose held
    /// references become its own.
    void restore(CoroutineFrame record, boolean release) {
        dropHeld(release);
        copyStateOf(record);
        syncHandle();
    }

    /// Releases the counted references this record, which [#recorded()] made, holds, or only drops them unless
    /// `release`: what a journal's commit does.
    void releaseRecord(boolean release) {
        dropHeld(release);
    }

    /// Ends it as cancelled without a cascade, releasing what it holds, or only dropping it unless `release`: what
    /// a rollback does with a coroutine started while its journal was open (design 7.4).
    void discard(boolean release) {
        dropHeld(release);
        dropSlots();
        dropResult();
        status = CANCELLED;
        holdsResult = false;
        awaited = null;
        ownsAwaited = false;
        waiters = null;
        waiterCount = 0;
        syncHandle();
    }

    /// Releases the counted references of its slots and its result if `release`, and clears them either way.
    private void dropHeld(boolean release) {
        var resultValues = resultReferences;
        if (release) {
            Counted.releaseAll(references);
            if (resultValues != null) {
                Counted.releaseAll(resultValues);
            }
        } else {
            Arrays.fill(references, null);
            if (resultValues != null) {
                Arrays.fill(resultValues, null);
            }
        }
    }

    /// Makes its state a copy of `source`'s, a coroutine of the same function and result type: slots, result,
    /// state, wait, status, waiters and sequence number; the references copied as they are, holding nothing more.
    private void copyStateOf(CoroutineFrame source) {
        ints = copied(source.ints);
        floats = copied(source.floats);
        longs = copied(source.longs);
        references = copied(source.references);
        var sourceInts = source.resultInts;
        resultInts = sourceInts == null ? null : sourceInts.clone();
        var sourceFloats = source.resultFloats;
        resultFloats = sourceFloats == null ? null : sourceFloats.clone();
        var sourceLongs = source.resultLongs;
        resultLongs = sourceLongs == null ? null : sourceLongs.clone();
        var sourceReferences = source.resultReferences;
        resultReferences = sourceReferences == null ? null : sourceReferences.clone();
        keepsResult = source.keepsResult;
        holdsResult = source.holdsResult;
        state = source.state;
        status = source.status;
        cancelRequested = source.cancelRequested;
        waitKind = source.waitKind;
        deadline = source.deadline;
        tickDeadline = source.tickDeadline;
        suspendedTick = source.suspendedTick;
        awaited = source.awaited;
        ownsAwaited = source.ownsAwaited;
        var sourceWaiters = source.waiters;
        waiters = sourceWaiters == null ? null : Arrays.copyOf(sourceWaiters, sourceWaiters.length);
        waiterCount = source.waiterCount;
        purgeAt = source.purgeAt;
        sequence = source.sequence;
    }

    /// Returns a copy of `values`, or `values` itself if it is empty: the slots of an ended coroutine stay shared.
    private static int[] copied(int[] values) {
        return values.length == 0 ? values : values.clone();
    }

    private static float[] copied(float[] values) {
        return values.length == 0 ? values : values.clone();
    }

    private static long[] copied(long[] values) {
        return values.length == 0 ? values : values.clone();
    }

    private static @Nullable Object[] copied(@Nullable Object[] values) {
        return values.length == 0 ? values : values.clone();
    }

    /// Adds one holder to each counted object of `values`: a storage as it is, even a pinned one, which a suspended
    /// frame shares with whatever pins it, so that a change copies it anyway; a function value as
    /// [FunctionValue#retain] does, which keeps a heap value as it is.
    private static void holdAll(@Nullable Object[] values) {
        for (var value : values) {
            if (value instanceof Storage storage) {
                storage.addHolder();
            } else if (value instanceof FunctionValue function && FunctionValue.retain(function) != function) {
                throw new IllegalStateException("a journal copied a function value a coroutine holds");
            }
        }
    }

    // What a save reads of it, between calls (milestone 10 design 6.1).

    /// Returns whether it is suspended: neither running nor ended.
    public boolean isSuspended() {
        return status == WAITING;
    }

    /// Returns whether it finished: its body returned.
    public boolean isFinished() {
        return status == FINISHED_STATUS;
    }

    /// Returns whether it holds a result its owner has not taken.
    public boolean holdsResult() {
        return holdsResult;
    }

    /// Returns what it waits for while suspended: [#WAIT_NEXT], [#WAIT_DEADLINE], [#WAIT_JOIN] or [#WAIT_TICK].
    public int waitKind() {
        return waitKind;
    }

    /// Returns the clock at which a wait with a deadline resumes.
    public double deadline() {
        return deadline;
    }

    /// Returns the tick at which a wait with a tick deadline resumes, [TickClock#NEVER] for never.
    public long tickDeadline() {
        return tickDeadline;
    }

    /// Returns the tick during which it last suspended.
    public long suspendedTick() {
        return suspendedTick;
    }

    /// Returns the coroutine it joined, `null` if none.
    public @Nullable CoroutineHandle joined() {
        return awaited;
    }

    /// Returns whether it owns the coroutine it joined: the child its pending `wait f(args)` started.
    public boolean ownsJoined() {
        return ownsAwaited;
    }

    /// Returns its reference frame slot `slot`, leaving it as it is.
    public @Nullable Object heldReference(int slot) {
        return references[slot];
    }

    /// Returns the `int` scalar `index` of its result.
    public int resultInt(int index) {
        return Objects.requireNonNull(resultInts, "no int scalars")[index];
    }

    /// Returns the `float` scalar `index` of its result.
    public float resultFloat(int index) {
        return Objects.requireNonNull(resultFloats, "no float scalars")[index];
    }

    /// Returns the `long` scalar `index` of its result.
    public long resultLong(int index) {
        return Objects.requireNonNull(resultLongs, "no long scalars")[index];
    }

    /// Returns the reference scalar `index` of its result.
    public @Nullable Object resultReference(int index) {
        return Objects.requireNonNull(resultReferences, "no reference scalars")[index];
    }

    // What a restore sets of it (milestone 10 design 6.4), on a coroutine [Scheduler#restoredCoroutine] made.

    /// Makes it suspended at the state `suspendedState`, since the tick `tick`, waiting as `kind` says: until the
    /// clock reaches `resumesAt` for [#WAIT_DEADLINE], until the tick `resumesAtTick` for [#WAIT_TICK], or for
    /// the end of `coroutine` for [#WAIT_JOIN], which it owns if `owned`. It joins the waiters of `coroutine` when
    /// the scheduler takes it ([Scheduler#restore]).
    public void restoreSuspension(
            int suspendedState,
            int kind,
            double resumesAt,
            long resumesAtTick,
            long tick,
            @Nullable CoroutineHandle coroutine,
            boolean owned) {
        state = suspendedState;
        waitKind = kind;
        deadline = resumesAt;
        tickDeadline = resumesAtTick;
        suspendedTick = tick;
        awaited = coroutine;
        ownsAwaited = owned;
        status = WAITING;
    }

    /// Makes it finished; holding its result if `withResult`, whose scalars the caller then stores. Its arrays are
    /// those of a coroutine that ended so: no slots, and no result unless it holds one.
    public void restoreFinished(boolean withResult) {
        status = FINISHED_STATUS;
        holdsResult = withResult;
        dropSlots();
        if (!withResult) {
            dropResult();
        }
        syncHandle();
    }

    /// Makes it cancelled, without slots or result, as a cancelled coroutine is.
    public void restoreCancelled() {
        status = CANCELLED;
        dropSlots();
        dropResult();
        syncHandle();
    }

    /// Stores `value` as the `int` scalar `index` of its result.
    public void storeResultInt(int index, int value) {
        Objects.requireNonNull(resultInts, "no int scalars")[index] = value;
    }

    /// Stores `value` as the `float` scalar `index` of its result.
    public void storeResultFloat(int index, float value) {
        Objects.requireNonNull(resultFloats, "no float scalars")[index] = value;
    }

    /// Stores `value` as the `long` scalar `index` of its result.
    public void storeResultLong(int index, long value) {
        Objects.requireNonNull(resultLongs, "no long scalars")[index] = value;
    }

    /// Stores `value`, which it owns from now on, as the reference scalar `index` of its result.
    public void storeResultReference(int index, @Nullable Object value) {
        Objects.requireNonNull(resultReferences, "no reference scalars")[index] = value;
    }

    /// Joins it to the waiters of the coroutine it waits for, if it is suspended joining one that has not ended:
    /// what a restored coroutine does as its scheduler takes it, in start order.
    void restoreWaiter() {
        var joinedHandle = awaited;
        var joined = joinedHandle == null ? null : joinedHandle.frame();
        if (status == WAITING && waitKind == WAIT_JOIN && joined != null && !joined.done()) {
            joined.addWaiter(this);
        }
    }

    void setStartSequence(long startSequence) {
        sequence = startSequence;
    }

    /// Appends to `text` a description of its state, without its slots' values: for the checks of tests
    /// ([Scheduler#describe()]).
    void describeTo(StringBuilder text) {
        text.append(resumeSlot.identity())
                .append(" #")
                .append(sequence)
                .append(" from ")
                .append(startingModule);
        text.append(": status ")
                .append(status)
                .append(", state ")
                .append(state)
                .append(", wait ")
                .append(waitKind);
        text.append(' ')
                .append(waitKind == WAIT_TICK ? tickDeadline : deadline)
                .append(" at ")
                .append(suspendedTick);
        text.append(", cancel ").append(cancelRequested).append(", result ").append(holdsResult);
        var joined = awaited;
        if (joined != null) {
            var joinedFrame = joined.frame();
            text.append(", joins #")
                    .append(joinedFrame == null ? -1 : joinedFrame.sequence)
                    .append(ownsAwaited ? " owned" : "");
        }
        text.append(", waiters ").append(waiterCount);
        text.append(", slots ").append(Arrays.toString(ints)).append(Arrays.toString(floats));
        if (longs.length > 0) {
            text.append(Arrays.toString(longs));
        }
        for (var reference : references) {
            text.append(reference == null ? " -" : " +");
        }
    }
}
