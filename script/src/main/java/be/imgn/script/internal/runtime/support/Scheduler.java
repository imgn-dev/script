package be.imgn.script.internal.runtime.support;

import be.imgn.script.ScriptTrap;
import be.imgn.script.TrapKind;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.runtime.FunctionIdentity;
import be.imgn.script.internal.runtime.VmEvents;
import java.lang.invoke.MethodHandle;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// The scheduler of a VM's coroutines (milestone 10 design 3.2): its clock, its tick, and its live coroutines in
/// start order. A start runs the coroutine at once and appends it to the list if it suspended; a tick
/// ([#tick(float)]) advances the clock, resumes each coroutine that was in the list when it began and is ready,
/// at most once, in start order, then compacts the list in place, dropping the coroutines that ended.
///
/// **Ends** (design 3.3). A coroutine that finishes during a tick has its waiters resumed, in start order, once
/// the resume that finished it returned, each accounted as a resume of the tick; a waiter that is **held** (its
/// function's module or its starting module disabled, or its starting module blocked in this tick) keeps waiting
/// for the coroutine that finished: a satisfied join, which the first tick that no longer holds it resumes, as it
/// does a join to a coroutine that finished outside a tick. A coroutine that ends without finishing (cancelled or
/// trapped) cancels its waiters, and a cancelled waiter the child its `wait f(args)` started. Both cascades use
/// work lists, never recursion; a cancel's runs no script code. A running coroutine, cancelled directly or by a
/// cascade, is only flagged: it ends at its next suspension or return. An end that began is completed: a
/// throwable inside its steps has them run once more, and if that fails too, the end stays pending until the
/// repair after the throwable ([#recountCoroutines()]), which also ends the coroutines a throwable left running
/// or in their start, and runs the cancellations left queued; the waiters a tick's queue still held keep
/// satisfied joins.
///
/// **A tick is a dispatch** (design 7.1): it keeps a record on the VM's [DispatchStack], whose handlers are the
/// coroutines it resumes. In a metered VM it adds a dispatch's depth, and the tick of an outermost [#tick(float)],
/// or of one a transaction's action makes directly, grants each starting module a share of the budget, as a host
/// raise grants each handler's module: a coroutine runs on the share of the module that started it, a resume
/// being timed as its function's module's. A trap ends its coroutine only and is handled as a handler's: counted
/// as a fault of the module it names, counted toward the allowance of the coroutine's starting module, which
/// blocks the module for the rest of the tick at its eighth, and kept as a suppressed exception of the tick's
/// first trap, which the tick throws at its end; in a metered VM, charged, and a budget trap blocks the starting
/// module when it spent its share, or ends the tick at once when it spent the call's budget.
///
/// An `Error` leaving a resume ends its coroutine as trapped; leaving a tick, it compacts the list and clears the
/// tick's work, so that no coroutine stays running and the next tick runs as usual.
///
/// It counts the live coroutines each module started (design 7.2), which [#counts()]'s cap bounds, and, in a
/// metered VM, charges each start's frame to the call's allocation budget and to the VM's size, which the frame's
/// end gives back.
///
/// **Transactions** (design 7.4). While a transaction is open, the scheduler keeps a [SchedulerJournal], which
/// every change of its list, its counts and its coroutines records first, and which a rollback writes back
/// ([#openJournal()], [#closeJournal(boolean, boolean)]); it makes the journal at the first such change, so that a
/// transaction that touches no coroutine allocates nothing here. A reload keeps one too, from its switch on (design
/// 6.4), so that its rollback undoes the coroutines the switch rebuilt and those its initialisers started.
///
/// Used on the VM's thread only. No static initialiser, no lambda, no string concatenation, as everywhere in this
/// package.
public final class Scheduler {

    /// The refusal of a tick while one runs: a host function a coroutine calls cannot advance the VM.
    public static final String TICK_REFUSAL = "the VM cannot advance during a tick";

    /// The name of the resume slot of the ended coroutines a restore rebuilds without their function.
    private static final String ENDED_NAME = "<ended>";

    private static final FunctionIdentity ENDED_IDENTITY =
            FunctionIdentity.coroutine(FunctionIdentity.GLOBAL_MODULE, ENDED_NAME);

    /// The coroutines a new list has room for before it grows.
    private static final int INITIAL_CAPACITY = 8;

    private final PinStack pinStack;
    private final ReturnRegisters registers;
    private final @Nullable Meter meter;

    /// The empty slot arrays every ended coroutine shares, so that an ended frame, which its handle keeps while it
    /// holds a result its owner can take, keeps no slot array (design 4.1).
    private final int[] noInts = new int[0];

    private final float[] noFloats = new float[0];
    private final long[] noLongs = new long[0];
    private final @Nullable Object[] noReferences = new Object[0];

    /// The VM's dispatch records and disabled modules (milestone 8 design ED2, ED3).
    private final DispatchStack dispatches;

    /// The VM's trap policy: the unwinding of a trapped call, fault counts, the nesting of host entries.
    private final VmEvents events;

    /// How a resume calls its slot's target.
    private final Resumer resumer;

    private final SubscriptionCounts counts = SubscriptionCounts.ofCoroutines();

    /// The ticks per second of a clock in ticks, whose [#clock] stays 0 and whose time is the tick count; 0 for a
    /// clock in seconds.
    private final int ticksPerSecond;

    private double clock;
    private long tick;

    /// The coroutines of the list, in start order, the first [#size] of them: suspended ones, and those that ended
    /// since the last compaction.
    private CoroutineFrame[] frames = new CoroutineFrame[INITIAL_CAPACITY];

    private int size;
    private long nextSequence;
    private boolean ticking;

    /// The coroutines that finished during the running tick and whose waiters it has not resumed yet, from
    /// [#finishedHead] to [#finishedTail]; `null` until the first.
    private @Nullable CoroutineFrame @Nullable [] finished;

    /// The live waiters each coroutine of [#finished] had when it ended, at the same positions.
    private CoroutineFrame @Nullable [] @Nullable [] finishedWaiters;

    private int finishedHead;
    private int finishedTail;

    /// The coroutines to cancel that the ends of others queued, the first [#cancelledCount] of them: their waiters,
    /// if they ended without finishing, and their owned children; `null` until the first.
    private @Nullable CoroutineFrame @Nullable [] cancelled;

    private int cancelledCount;
    private boolean cascading;

    /// The coroutine whose end began and is not complete, `null` if none: one a throwable left half-ended, until
    /// the end's own retry or the repair after the throwable completes it, with the status it ends with.
    private @Nullable CoroutineFrame ending;

    private int endingStatus;

    /// The coroutines whose start runs, innermost last, the first [#firstRunDepth] of them: a start pushes its
    /// coroutine and pops it when it returns, so that the ones a throwable left stay until the repair.
    private @Nullable CoroutineFrame[] firstRuns = new CoroutineFrame[0];

    private int firstRunDepth;

    /// Whether a transaction or a reload opened a journal that is not closed yet (design 7.4): the one field each
    /// change tests.
    private boolean journalOpen;

    /// The journal of the open transaction, made at its first change: `null` while none is open, and while the open
    /// transaction changed nothing, so that a transaction without coroutines allocates nothing here.
    private @Nullable SchedulerJournal journal;

    /// The clock, the tick and the next start sequence number when the open journal opened, which a rollback puts
    /// back.
    private double journalClock;

    private long journalTick;
    private long journalSequence;

    /// The mark of the last journal opened, from 1: each journal's own.
    private long journalMarks;

    /// The resume slot of the ended coroutines a restore rebuilt without their function, made at the first.
    private @Nullable FunctionSlot endedSlot;

    /// Creates the scheduler of a VM whose pin stack is `pinStack`, whose return registers are `registers`, whose
    /// meter is `meter`, `null` if it is unmetered, whose dispatches keep their records and disabled modules in
    /// `dispatches`, and whose trap policy `events` applies; `resumer` calls the resume methods. Its clock counts
    /// `ticksPerSecond` ticks per second, or seconds if it is 0.
    public Scheduler(
            PinStack pinStack,
            ReturnRegisters registers,
            @Nullable Meter meter,
            DispatchStack dispatches,
            VmEvents events,
            Resumer resumer,
            int ticksPerSecond) {
        this.ticksPerSecond = ticksPerSecond;
        this.pinStack = pinStack;
        this.registers = registers;
        this.meter = meter;
        this.dispatches = dispatches;
        this.events = events;
        this.resumer = resumer;
    }

    /// Returns the clock, in seconds since the VM was created; always 0 for a clock in ticks, whose time is
    /// [#ticks()].
    public double clock() {
        return clock;
    }

    /// Returns the ticks per second of a clock in ticks, or 0 for a clock in seconds.
    public int ticksPerSecond() {
        return ticksPerSecond;
    }

    /// Returns the number of ticks so far.
    public long ticks() {
        return tick;
    }

    /// Returns the live coroutines each module started, with their cap.
    public SubscriptionCounts counts() {
        return counts;
    }

    /// Returns the VM's pin stack.
    PinStack pinStack() {
        return pinStack;
    }

    /// Returns the VM's return registers, which results cross as a call's do (design 4.6).
    ReturnRegisters registers() {
        return registers;
    }

    /// Returns the empty `int` slots of ended coroutines.
    int[] noInts() {
        return noInts;
    }

    /// Returns the empty `float` slots of ended coroutines.
    float[] noFloats() {
        return noFloats;
    }

    /// Returns the empty `long` slots of ended coroutines.
    long[] noLongs() {
        return noLongs;
    }

    /// Returns the empty reference slots of ended coroutines.
    @Nullable
    Object[] noReferences() {
        return noReferences;
    }

    /// Returns whether a tick runs.
    public boolean ticking() {
        return ticking;
    }

    /// Returns the number of live coroutines: running or suspended.
    public int liveCount() {
        var live = 0;
        for (var index = 0; index < size; index++) {
            if (!frames[index].done()) {
                live++;
            }
        }
        return live;
    }

    /// Returns whether a coroutine lives.
    public boolean hasLive() {
        return liveCount() > 0;
    }

    /// Returns the counted references that the frames of the suspended coroutines hold (design 4.3), and the
    /// results their finished owned children hold (4.6), frame by frame in start order, then by slot: roots of a
    /// recount and of the walk of the VM's size. A frozen copy is left out, an installation's constant or a copy
    /// whose bytes a frame's own do not count, as a string is.
    public List<Object> heldReferences() {
        var held = new ArrayList<Object>();
        for (var index = 0; index < size; index++) {
            frames[index].addHeldReferences(held);
        }
        return held;
    }

    /// Returns the bytes the live coroutines add to the VM's size, with the scalars of the results their finished
    /// owned children hold (design 7.2).
    public long liveBytes() {
        var bytes = 0L;
        for (var index = 0; index < size; index++) {
            var frame = frames[index];
            if (!frame.done()) {
                bytes += frame.bytes();
                var child = frame.ownedChild();
                if (child != null && child.holdsResult()) {
                    bytes += child.resultBytes();
                }
            }
        }
        return bytes;
    }

    /// Takes `bytes`, those of the scalars of a result a finished coroutine held until now, from the VM's size.
    void resultReleased(long bytes) {
        var vmMeter = meter;
        if (vmMeter != null && bytes > 0) {
            vmMeter.shrink(bytes);
        }
    }

    /// Returns how many waiters the live coroutines list, cancelled ones included; for the checks of tests.
    public int listedWaiters() {
        var listed = 0;
        for (var index = 0; index < size; index++) {
            listed += frames[index].listedWaiters();
        }
        return listed;
    }

    /// Creates a coroutine of the function whose resume slot is `resumeSlot`, started by the module of index
    /// `startingModule`, whose result has `resultInts`, `resultFloats`, `resultLongs` and `resultReferences`
    /// scalars of each kind, not started yet: the start method writes its parameters, then
    /// [#start(CoroutineFrame)] runs it. A coroutine that `keepsResult`, one a `wait f(args)` starts, keeps its
    /// result when it finishes, until its waiter takes it.
    ///
    /// @throws ScriptTrap `too many coroutines`, if the module started as many live coroutines as the cap allows;
    ///     in a metered VM, `allocation budget exceeded` or `vm size exceeded`, before anything changed
    CoroutineFrame create(
            FunctionSlot resumeSlot,
            int startingModule,
            int resultInts,
            int resultFloats,
            int resultLongs,
            int resultReferences,
            boolean keepsResult) {
        counts.checkCap(startingModule);
        var bytes =
                CoroutineFrame.bytesOf(resumeSlot.layout(), resultInts, resultFloats, resultLongs, resultReferences);
        var vmMeter = meter;
        if (vmMeter != null) {
            vmMeter.allocate(bytes);
            vmMeter.grow(bytes);
        }
        recordListChange();
        counts.activated(startingModule);
        var frame = new CoroutineFrame(this, resumeSlot, startingModule, keepsResult)
                .withResult(resultInts, resultFloats, resultLongs, resultReferences);
        var open = journal;
        if (open != null) {
            open.created(frame);
        }
        return frame;
    }

    /// Runs `frame`, which [#create] made, until its first suspension or its end, appends it to the list and gives
    /// it its start sequence number if it suspended, and returns its handle. While the start runs, the coroutine is
    /// on the stack of first runs; it leaves it when the start returns, or when a throwable leaves the start and
    /// the coroutine has ended or its end is pending. One that a throwable left neither ended nor listed (suspended
    /// before it was appended) stays there, so that the repair after the throwable ends it as trapped
    /// ([#repair()]): so between calls, the stack holds only coroutines the repair has to end.
    ///
    /// @throws ScriptTrap what its first run throws, the coroutine then ended as trapped
    CoroutineHandle start(CoroutineFrame frame) {
        var position = pushFirstRun(frame);
        var started = false;
        try {
            if (resume(frame)) {
                RuntimeHooks.reach(RuntimeHooks.COROUTINE_START);
                append(frame);
            }
            started = true;
        } finally {
            if (started || frame.done() || ending == frame) {
                popFirstRun(position);
            }
        }
        return frame.handle();
    }

    /// Pushes `frame` on the stack of first runs and returns its position there.
    private int pushFirstRun(CoroutineFrame frame) {
        if (firstRunDepth == firstRuns.length) {
            firstRuns = Arrays.copyOf(firstRuns, Math.max(INITIAL_CAPACITY, 2 * firstRuns.length));
        }
        firstRuns[firstRunDepth] = frame;
        return firstRunDepth++;
    }

    /// Takes the coroutine at `position` off the stack of first runs, and the stack's top down to the last entry
    /// left: those of inner starts a throwable left stay for the repair.
    private void popFirstRun(int position) {
        firstRuns[position] = null;
        while (firstRunDepth > 0 && firstRuns[firstRunDepth - 1] == null) {
            firstRunDepth--;
        }
    }

    /// Advances the clock by `seconds` and runs one tick (design 3.2): resumes once each coroutine that was in the
    /// list when the tick began, is ready and is not held, in start order, each waiter of one that finishes once
    /// more, then compacts the list. A trap ends its coroutine only: the tick goes on, and throws the first trap at
    /// its end, the later ones suppressed.
    ///
    /// In a metered VM, the tick adds a dispatch's depth, [Meter#DISPATCH_DEPTH], and grants each starting module a
    /// share of the budget when its host entry lets it (design 7.1).
    ///
    /// @throws IllegalStateException if a tick runs
    /// @throws ScriptTrap the first trap a coroutine ended with; in a metered VM, `call depth exceeded` before
    ///     anything changed, and a budget trap that spent the call's budget, at once
    public void tick(float seconds) {
        if (ticking) {
            throw new IllegalStateException(TICK_REFUSAL);
        }
        var vmMeter = meter;
        var foundDepth = 0;
        if (vmMeter != null) {
            foundDepth = vmMeter.depth();
            vmMeter.enter(0, Meter.DISPATCH_DEPTH);
        }
        ticking = true;
        dispatches.pushTick(vmMeter == null ? 0 : vmMeter.depth(), events.hostNesting());
        ScriptTrap first = null;
        var omitted = 0;
        try {
            clock += seconds;
            tick++;
            var count = size;
            for (var index = 0; index < count; index++) {
                var frame = frames[index];
                if (frame.readyAt(tick, clock) && !held(frame)) {
                    first = runReady(frame, first);
                }
            }
            omitted = dispatches.omitted();
        } finally {
            dispatches.popTick();
            compact();
            clearFinished();
            ticking = false;
            if (vmMeter != null) {
                vmMeter.restoreDepth(foundDepth);
            }
        }
        if (first != null) {
            if (omitted > 0) {
                ApiAccess.factory().addOmittedTraps(first, omitted);
            }
            throw first;
        }
    }

    /// Runs `frame`, ready in the running tick whose first trap so far is `first`, then the waiters of the
    /// coroutines that finish meanwhile, and returns the tick's first trap then. A join to a coroutine that ended
    /// without finishing cancels `frame` instead.
    private @Nullable ScriptTrap runReady(CoroutineFrame frame, @Nullable ScriptTrap first) {
        var joined = frame.awaited();
        if (frame.joinsEnded() && joined != null) {
            if (joined.status() != CoroutineFrame.FINISHED_STATUS) {
                end(frame, CoroutineFrame.CANCELLED);
                return first;
            }
            frame.forgetJoin();
        }
        return resumeWaiters(resumeInTick(frame, first));
    }

    /// Resumes the waiters of the coroutines that finished during the running tick, whose first trap so far is
    /// `first`, in the order they finished, each's in start order, and those of the coroutines that finish
    /// meanwhile, and returns the tick's first trap then. A held waiter keeps waiting: a satisfied join.
    private @Nullable ScriptTrap resumeWaiters(@Nullable ScriptTrap first) {
        var trap = first;
        var queue = finished;
        var waiterQueue = finishedWaiters;
        while (queue != null && waiterQueue != null && finishedHead < finishedTail) {
            var ended = queue[finishedHead];
            var waiters = waiterQueue[finishedHead];
            queue[finishedHead] = null;
            waiterQueue[finishedHead++] = null;
            if (ended != null && waiters != null) {
                trap = resumeJoined(ended, waiters, trap);
            }
            queue = finished;
            waiterQueue = finishedWaiters;
        }
        finishedHead = 0;
        finishedTail = 0;
        return trap;
    }

    /// Resumes `waiters`, the live waiters of `ended`, which finished, in start order, in the running tick whose
    /// first trap so far is `first`, and returns the tick's first trap then. In a metered VM, the sort is charged
    /// as work, `k * ceil(log2 k)` for `k` waiters (design 3.3), on the share of `ended`'s starting module, a
    /// budget trap of the charge handled as a trap of `ended`'s resume.
    private @Nullable ScriptTrap resumeJoined(
            CoroutineFrame ended, CoroutineFrame[] waiters, @Nullable ScriptTrap first) {
        var trap = first;
        var vmMeter = meter;
        if (vmMeter != null && waiters.length > 1) {
            trap = chargeSort(vmMeter, ended, waiters.length, trap);
        }
        sortBySequence(waiters);
        for (var waiter : waiters) {
            if (!waiter.done() && waiter.awaited() == ended.handle() && !held(waiter)) {
                waiter.forgetJoin();
                trap = resumeInTick(waiter, trap);
            }
        }
        return trap;
    }

    /// Charges `vmMeter` the sort of `count` waiters of `ended` in the running tick whose first trap so far is
    /// `first`, and returns the tick's first trap then.
    private @Nullable ScriptTrap chargeSort(
            Meter vmMeter, CoroutineFrame ended, int count, @Nullable ScriptTrap first) {
        var pinDepth = pinStack.depth();
        try {
            dispatches.startCoroutine(ended.startingModule(), ended.resumeSlot().moduleIndex());
            vmMeter.chargeWork((long) count * (Long.SIZE - Long.numberOfLeadingZeros(count - 1L)));
            return first;
        } catch (ScriptTrap trap) {
            return trapped(ended, trap, pinDepth, first);
        }
    }

    /// Resumes `frame` in a tick whose first trap so far is `first`, `null` if none, and returns its first trap
    /// then: a trap is handled as a handler's trap of a dispatch ([#trapped]). The resume runs on the share of the
    /// coroutine's starting module, if the tick grants shares, and is timed as its function's module's.
    private @Nullable ScriptTrap resumeInTick(CoroutineFrame frame, @Nullable ScriptTrap first) {
        var pinDepth = pinStack.depth();
        try {
            dispatches.startCoroutine(frame.startingModule(), frame.resumeSlot().moduleIndex());
            resume(frame);
            return first;
        } catch (ScriptTrap trap) {
            return trapped(frame, trap, pinDepth, first);
        }
    }

    /// Applies the trap policy of a dispatch (milestone 8 design ED1, ED4, ED5, FI1) to `trap`, which ended
    /// `frame`, resumed by the running tick at the pin stack's depth `pinDepth`, and returns the tick's first trap,
    /// `first` or `trap`: unwinds what the resume left, counts the trap as a fault, then, unless a dispatch of the
    /// VM reported it already, charges it in a metered VM and counts it toward the allowance of the coroutine's
    /// starting module, which blocks the module at its eighth. A budget trap that spent the starting module's share
    /// in a tick that grants shares blocks that module for the rest of the tick; one that spent the call's budget
    /// leaves the tick at once, the earlier traps suppressed.
    private @Nullable ScriptTrap trapped(
            CoroutineFrame frame, ScriptTrap trap, int pinDepth, @Nullable ScriptTrap first) {
        events.abandon(trap, pinDepth);
        var vmMeter = meter;
        if (vmMeter != null) {
            vmMeter.restoreDepth(dispatches.top());
        }
        events.countFault(trap, ModuleIndex.NONE);
        var granting = dispatches.grantingTick();
        var access = ApiAccess.factory();
        access.noteEntryPoint(trap, frame.resumeSlot().identity().scriptFunction());
        if (vmMeter != null && isBudgetTrap(trap) && vmMeter.exhausted()) {
            if (!granting) {
                throw withEarlierTraps(trap, first, null);
            }
            dispatches.block(frame.startingModule());
            access.markReported(trap, dispatches);
        } else if (access.markReported(trap, dispatches)) {
            if (vmMeter != null) {
                chargeTrap(vmMeter, frame, trap, first, granting);
            }
            dispatches.countTrap(frame.startingModule());
        }
        if (first == null) {
            return trap;
        }
        if (trap != first && dispatches.keepTrap()) {
            first.addSuppressed(trap);
        }
        return first;
    }

    /// Charges `trap`, which ended `frame`, against the share the resume ran on, `vmMeter`'s running one (ED4): a
    /// tick that grants shares blocks `frame`'s starting module if that spends its share; any other rethrows the
    /// budget trap of the spent budget at once, with `first`, the tick's first trap so far, and `trap` suppressed
    /// (ED5).
    private void chargeTrap(
            Meter vmMeter, CoroutineFrame frame, ScriptTrap trap, @Nullable ScriptTrap first, boolean granting) {
        if (granting) {
            if (vmMeter.chargeTrapQuietly()) {
                dispatches.block(frame.startingModule());
            }
            return;
        }
        try {
            vmMeter.chargeTrap();
        } catch (ScriptTrap exhausted) {
            throw withEarlierTraps(exhausted, first, trap);
        }
    }

    /// Returns `budget`, a budget trap leaving the tick, with `first`, the tick's first trap so far, and `other`,
    /// when they are not `null` and differ from it, added as suppressed exceptions (ED5).
    private ScriptTrap withEarlierTraps(ScriptTrap budget, @Nullable ScriptTrap first, @Nullable ScriptTrap other) {
        if (first != null && first != budget) {
            var omitted = dispatches.omitted();
            if (omitted > 0) {
                ApiAccess.factory().addOmittedTraps(first, omitted);
            }
            budget.addSuppressed(first);
        }
        if (other != null && other != budget && other != first) {
            budget.addSuppressed(other);
        }
        return budget;
    }

    private static boolean isBudgetTrap(ScriptTrap trap) {
        return trap.kind() == TrapKind.EXECUTION_BUDGET_EXCEEDED || trap.kind() == TrapKind.ALLOCATION_BUDGET_EXCEEDED;
    }

    /// Returns whether `frame` is held (design 3.2): its function's module or its starting module is disabled, or,
    /// during a tick, the tick blocked its starting module.
    private boolean held(CoroutineFrame frame) {
        var starting = frame.startingModule();
        if (dispatches.isDisabled(frame.resumeSlot().moduleIndex()) || dispatches.isDisabled(starting)) {
            return true;
        }
        return ticking && dispatches.blocked(starting);
    }

    /// Cancels `frame` (design 2.5): ends it at once if it is suspended, with the cascade of its end, or flags it
    /// if it runs, to end at its next suspension or return; nothing if it has ended.
    void cancel(CoroutineFrame frame) {
        cancelOne(frame);
        runCancellations();
    }

    /// Cancels every live coroutine the module of index `moduleIndex` started or whose function it defines, and
    /// returns how many, counted before any is cancelled, so that those a cascade ends count too: those suspended
    /// end at once, with the cascades of their ends, those running are flagged (design 7.3).
    public int cancelOfModule(int moduleIndex) {
        var matching = 0;
        for (var index = 0; index < size; index++) {
            if (isLiveOf(frames[index], moduleIndex)) {
                matching++;
            }
        }
        for (var index = 0; index < size; index++) {
            if (isLiveOf(frames[index], moduleIndex)) {
                cancelOne(frames[index]);
                runCancellations();
            }
        }
        return matching;
    }

    /// Returns whether `frame` lives, is not flagged, and was started by the module of index `moduleIndex` or runs
    /// a function it defines.
    private static boolean isLiveOf(CoroutineFrame frame, int moduleIndex) {
        return !frame.done()
                && !frame.cancelRequested()
                && (frame.startingModule() == moduleIndex || frame.resumeSlot().moduleIndex() == moduleIndex);
    }

    /// Cancels every live coroutine of a failed installation (milestone 10 design 6.4): those whose function's
    /// resume slot is one of `slots`, the installation's, and those the module of index `moduleIndex`, whose
    /// installation failed, started.
    public void cancelInstallation(Set<FunctionSlot> slots, int moduleIndex) {
        for (var index = 0; index < size; index++) {
            var frame = frames[index];
            if (!frame.done() && (frame.startingModule() == moduleIndex || slots.contains(frame.resumeSlot()))) {
                cancelOne(frame);
                runCancellations();
            }
        }
    }

    /// Runs `frame`'s resume method once, and returns whether it suspended; ends it if it returned, was cancelled
    /// meanwhile, or let a throwable out, which then propagates.
    private boolean resume(CoroutineFrame frame) {
        var returned = false;
        try {
            frame.markRunning(pinStack.depth());
            var result = resumer.resume(frame.resumeSlot().target(), frame);
            returned = true;
            if (frame.cancelRequested()) {
                end(frame, CoroutineFrame.CANCELLED);
                return false;
            }
            if (result == CoroutineFrame.SUSPENDED) {
                return true;
            }
            end(frame, CoroutineFrame.FINISHED_STATUS);
            return false;
        } finally {
            if (!returned) {
                end(frame, CoroutineFrame.TRAPPED);
            }
        }
    }

    /// Ends `frame` with the status `status`, then runs the cascade of its end: during a tick, a coroutine that
    /// finished has its waiters resumed once the running resume returns, and outside one they keep waiting for
    /// it, a satisfied join for the next tick; any other end cancels its waiters and its owned child at once.
    private void end(CoroutineFrame frame, int status) {
        endQuietly(frame, status);
        runCancellations();
    }

    /// Ends `frame` with the status `status` (design 3.3), through [#completeEnd], whose steps it runs once more if
    /// a throwable leaves them, before the throwable goes on (a second throwable replacing it); if that fails too,
    /// the end stays pending, and the repair after the throwable ([#recountCoroutines()]) completes it. So an end
    /// that began is completed: once ended, a coroutine references no waiter, child or slot data, and its count and
    /// bytes are freed once.
    private void endQuietly(CoroutineFrame frame, int status) {
        ending = frame;
        endingStatus = status;
        var completed = false;
        try {
            RuntimeHooks.reach(RuntimeHooks.COROUTINE_END);
            completeEnd(frame, status);
            completed = true;
        } finally {
            if (!completed) {
                completeEnd(frame, status);
            }
        }
    }

    /// Runs the steps of the end of `frame` with the status `status` that are not done yet, each of which a second
    /// run skips once done: marks it ended, takes its waiters and its owned child from it, has it release its
    /// frame, and only then frees its slot of its starting module's count and its bytes of the VM's size, once,
    /// while it is the pending end. Its waiters go to the running tick's queue if it finished during a tick, else,
    /// if it finished, keep waiting, satisfied joins through their own join; otherwise they go, with a child that
    /// runs, to the coroutines to cancel ([#runCancellations()]), and a child that finished releases its result. A
    /// waiter or a child that a throwable keeps from being cancelled still joins an ended coroutine, which the
    /// next tick handles, or runs on unowned. The list drops `frame` at the next compaction.
    private void completeEnd(CoroutineFrame frame, int status) {
        recordListChange();
        if (!frame.done()) {
            frame.markEnded(status);
        }
        RuntimeHooks.reach(RuntimeHooks.COROUTINE_END);
        var waiters = frame.takeLiveWaiters();
        var child = frame.ownedChild();
        if (child != null && !child.done()) {
            child.disown();
        }
        frame.detach();
        RuntimeHooks.reach(RuntimeHooks.COROUTINE_END);
        frame.releaseFrame();
        RuntimeHooks.reach(RuntimeHooks.COROUTINE_END);
        if (ending == frame) {
            ending = null;
            counts.deactivated(frame.startingModule());
            var vmMeter = meter;
            if (vmMeter != null) {
                vmMeter.shrink(frame.bytes() - (frame.holdsResult() ? frame.resultBytes() : 0));
            }
        }
        queueDependants(frame, status, waiters, child);
    }

    /// Queues what the end of `frame` with the status `status` took from it: `child`, its owned child, `null` if
    /// none, to cancel if it runs, else releasing its result, and `waiters`, its live waiters, `null` if none, to
    /// resume in the running tick if it finished in one, else to cancel unless it finished.
    private void queueDependants(
            CoroutineFrame frame, int status, CoroutineFrame @Nullable [] waiters, @Nullable CoroutineFrame child) {
        if (child != null) {
            if (child.done()) {
                child.releaseResult();
            } else {
                pushCancelled(child);
            }
        }
        if (waiters == null) {
            return;
        }
        if (status != CoroutineFrame.FINISHED_STATUS) {
            for (var waiter : waiters) {
                pushCancelled(waiter);
            }
        } else if (ticking) {
            addFinished(frame, waiters);
        }
    }

    /// Repairs the coroutines ([#repair()]), then rebuilds the per-module counts of live coroutines from the list
    /// (design 7.2), in O(live): what the recount after a throwable that left a host entry does, since one that
    /// leaves an end halfway may leave the count of the coroutine's starting module off by one. While a journal is
    /// open, it records the counts first.
    public void recountCoroutines() {
        repair();
        recordListChange();
        counts.clear();
        for (var index = 0; index < size; index++) {
            if (!frames[index].done()) {
                counts.activated(frames[index].startingModule());
            }
        }
    }

    /// Brings every coroutine to a consistent state after a throwable that left a host entry (design 3.3): an end
    /// that a throwable left pending is completed, a coroutine whose start a throwable left and which has not
    /// ended is ended as trapped, and a listed coroutine found running, which no resume runs now,
    /// is ended as trapped, as a resume that let a throwable out ends it; then the cancellations their ends queue
    /// run. Called between calls only, so no coroutine runs.
    private void repair() {
        var pending = ending;
        if (pending != null) {
            completeEnd(pending, endingStatus);
        }
        for (var index = 0; index < firstRunDepth; index++) {
            var frame = firstRuns[index];
            if (frame != null && !frame.done()) {
                endQuietly(frame, CoroutineFrame.TRAPPED);
            }
            firstRuns[index] = null;
        }
        firstRunDepth = 0;
        for (var index = 0; index < size; index++) {
            if (frames[index].status() == CoroutineFrame.RUNNING) {
                endQuietly(frames[index], CoroutineFrame.TRAPPED);
            }
        }
        runCancellations();
    }

    /// Returns how many coroutines the stack of first runs holds: starts that run, and those a throwable left that
    /// the repair ends; for the checks of tests.
    public int firstRunDepth() {
        return firstRunDepth;
    }

    /// Returns whether an end a throwable left is pending, which the repair after it completes; for the checks of
    /// tests.
    public boolean endPending() {
        return ending != null;
    }

    /// Cancels `frame`, unless it has ended: ends it if it is suspended, queueing the cancels of its end's cascade,
    /// or flags it if it runs.
    private void cancelOne(CoroutineFrame frame) {
        switch (frame.status()) {
            case CoroutineFrame.WAITING -> endQuietly(frame, CoroutineFrame.CANCELLED);
            case CoroutineFrame.RUNNING -> frame.requestCancel();
            default -> {
                // An ended coroutine stays ended.
            }
        }
    }

    /// Cancels the coroutines the cascades of ends queued, and those their own ends queue, unless a cascade runs
    /// already, which cancels them. No script code runs, so no cascade starts inside another but through this
    /// method. A throwable that leaves it keeps what is left in the queue, which the repair after it cancels
    /// ([#repair()]), or the next run of this method, whichever comes first.
    private void runCancellations() {
        if (cascading) {
            return;
        }
        cascading = true;
        try {
            var stack = cancelled;
            while (stack != null && cancelledCount > 0) {
                RuntimeHooks.reach(RuntimeHooks.CASCADE);
                var next = stack[--cancelledCount];
                stack[cancelledCount] = null;
                if (next != null) {
                    cancelOne(next);
                }
                stack = cancelled;
            }
        } finally {
            cascading = false;
        }
    }

    private void pushCancelled(CoroutineFrame frame) {
        var stack = cancelled;
        if (stack == null) {
            stack = new CoroutineFrame[INITIAL_CAPACITY];
            cancelled = stack;
        } else if (cancelledCount == stack.length) {
            stack = Arrays.copyOf(stack, 2 * stack.length);
            cancelled = stack;
        }
        stack[cancelledCount++] = frame;
    }

    /// Queues `frame`, which finished during the running tick, with `waiters`, the live waiters its end took from
    /// it, for the tick to resume.
    private void addFinished(CoroutineFrame frame, CoroutineFrame[] waiters) {
        var queue = finished;
        var waiterQueue = finishedWaiters;
        if (queue == null || waiterQueue == null) {
            queue = new CoroutineFrame[INITIAL_CAPACITY];
            waiterQueue = new CoroutineFrame[INITIAL_CAPACITY][];
            finished = queue;
            finishedWaiters = waiterQueue;
        } else if (finishedTail == queue.length) {
            queue = Arrays.copyOf(queue, 2 * queue.length);
            waiterQueue = Arrays.copyOf(waiterQueue, 2 * waiterQueue.length);
            finished = queue;
            finishedWaiters = waiterQueue;
        }
        queue[finishedTail] = frame;
        waiterQueue[finishedTail++] = waiters;
    }

    /// Drops the finished coroutines whose waiters the tick did not resume, which a throwable leaving it left: their
    /// ends took their waiters from them, which keep waiting, satisfied joins for the next tick.
    private void clearFinished() {
        var queue = finished;
        var waiterQueue = finishedWaiters;
        if (queue != null && waiterQueue != null) {
            Arrays.fill(queue, 0, finishedTail, null);
            Arrays.fill(waiterQueue, 0, finishedTail, null);
        }
        finishedHead = 0;
        finishedTail = 0;
    }

    /// Sorts `waiters` by their start sequence numbers, a stable merge sort.
    private static void sortBySequence(CoroutineFrame[] waiters) {
        var length = waiters.length;
        if (length < 2) {
            return;
        }
        var source = waiters;
        var target = new CoroutineFrame[length];
        var sortedInPlace = true;
        for (var width = 1; width < length; width *= 2) {
            for (var start = 0; start < length; start += 2 * width) {
                var middle = Math.min(start + width, length);
                var stop = Math.min(start + 2 * width, length);
                var left = start;
                var right = middle;
                for (var next = start; next < stop; next++) {
                    if (left < middle && (right >= stop || source[left].sequence() <= source[right].sequence())) {
                        target[next] = source[left++];
                    } else {
                        target[next] = source[right++];
                    }
                }
            }
            var swapped = source;
            source = target;
            target = swapped;
            sortedInPlace = !sortedInPlace;
        }
        if (!sortedInPlace) {
            System.arraycopy(source, 0, waiters, 0, length);
        }
    }

    private void append(CoroutineFrame frame) {
        recordListChange();
        if (size == frames.length) {
            frames = Arrays.copyOf(frames, size * 2);
        }
        frames[size++] = frame;
        frame.setSequence(nextSequence++);
    }

    /// Drops the coroutines that ended from the list, keeping the others in start order.
    private void compact() {
        var kept = 0;
        for (var index = 0; index < size; index++) {
            var frame = frames[index];
            if (!frame.done()) {
                frames[kept++] = frame;
            } else if (kept == index) {
                // The first coroutine dropped: the list is unchanged before it, so a tick that drops none, in a
                // VM without coroutines above all, makes no journal.
                recordListChange();
            }
        }
        Arrays.fill(frames, kept, size, null);
        size = kept;
    }

    /// Opens the journal of a transaction (design 7.4): from now on, every change of the scheduler and of its
    /// coroutines is recorded first, until [#closeJournal(boolean, boolean)].
    public void openJournal() {
        journalOpen = true;
        journal = null;
        journalClock = clock;
        journalTick = tick;
        journalSequence = nextSequence;
    }

    /// Closes the journal [#openJournal()] opened: keeps the changes made since if `commit`, or rolls the scheduler
    /// back to what it was when the journal opened. Either way, the counted references the journal or the changed
    /// coroutines hold are released if `release`, or only dropped when the counts are dirty and a recount follows.
    /// A rollback discards the coroutines started since, without cascades, writes back every coroutine the
    /// journal recorded, then the list, the counts, the clock and the tick.
    public void closeJournal(boolean commit, boolean release) {
        if (!journalOpen) {
            return;
        }
        journalOpen = false;
        var open = journal;
        journal = null;
        if (commit) {
            if (open != null) {
                open.commit(release);
            }
            return;
        }
        if (open != null) {
            open.rollBackFrames(release);
            var recordedFrames = open.frames();
            var recordedCounts = open.counts();
            if (recordedFrames != null && recordedCounts != null) {
                frames = recordedFrames;
                size = open.size();
                counts.restore(recordedCounts);
            }
        }
        clock = journalClock;
        tick = journalTick;
        nextSequence = journalSequence;
        clearRepairWork();
    }

    /// Forgets the work a throwable may have left for the repair: a pending end, the coroutines on the stack of
    /// first runs and the cancellations queued. What a rollback does, since the journal opened without any and the
    /// coroutines it rolls back are as they were before that work began, and a restore, whose list replaces them.
    private void clearRepairWork() {
        ending = null;
        Arrays.fill(firstRuns, null);
        firstRunDepth = 0;
        var queue = cancelled;
        if (queue != null) {
            Arrays.fill(queue, null);
        }
        cancelledCount = 0;
    }

    /// Returns how many journals the scheduler made: one per open journal that saw a change, none for a
    /// transaction that changed no coroutine, the list or the counts.
    public long journalsMade() {
        return journalMarks;
    }

    /// Has the open journal, if any, record `frame` before its first change while it is open.
    void recordChange(CoroutineFrame frame) {
        if (journalOpen) {
            changeJournal().record(frame);
        }
    }

    /// Has the open journal, if any, record the list and the counts before the first change of either.
    private void recordListChange() {
        if (journalOpen) {
            changeJournal().recordList(frames, size, counts);
        }
    }

    /// Returns the journal of the open transaction, made at the first change since it opened.
    private SchedulerJournal changeJournal() {
        var open = journal;
        if (open == null) {
            open = new SchedulerJournal(++journalMarks);
            journal = open;
        }
        return open;
    }

    /// Returns the live coroutines, in start order: what a save writes first (design 6.1).
    public List<CoroutineFrame> liveCoroutines() {
        var live = new ArrayList<CoroutineFrame>();
        for (var index = 0; index < size; index++) {
            if (!frames[index].done()) {
                live.add(frames[index]);
            }
        }
        return live;
    }

    /// Returns a coroutine of the function whose resume slot is `resumeSlot`, started by the module of index
    /// `startingModule`, whose result has `resultInts`, `resultFloats`, `resultLongs` and `resultReferences`
    /// scalars of each kind, and which keeps its result if `keepsResult`, as a restore rebuilds it (design 6.4):
    /// neither counted, listed nor charged, and not started; the restore sets its state, then [#restore] takes it
    /// if it is suspended.
    public CoroutineFrame restoredCoroutine(
            FunctionSlot resumeSlot,
            int startingModule,
            int resultInts,
            int resultFloats,
            int resultLongs,
            int resultReferences,
            boolean keepsResult) {
        return new CoroutineFrame(this, resumeSlot, startingModule, keepsResult)
                .withResult(resultInts, resultFloats, resultLongs, resultReferences);
    }

    /// Returns whether `handle` is one [#endedCoroutine] made: a coroutine without its function, which a save
    /// writes as ended, finished or not, whatever result its owner is still owed: only a function returning `()`
    /// leaves such a child to an owner.
    public static boolean isEndedShell(CoroutineHandle handle) {
        return handle.resumeSlot().identity().equals(ENDED_IDENTITY);
    }

    /// Returns the handle of a coroutine that ended, finished if `finished`, else cancelled, as a restore rebuilds
    /// one a save names no function of (statuses 0 and 3, design 6.1): all its handles and its owner can ask of it
    /// is whether it ended and how, and a finished one has no result to take, so it keeps no frame. Its resume
    /// slot is one of no function, which nothing links.
    public CoroutineHandle endedCoroutine(boolean finished) {
        var slot = endedSlot;
        if (slot == null) {
            slot = FunctionSlot.unlinked(ENDED_IDENTITY, CaptureLayout.none());
            endedSlot = slot;
        }
        return CoroutineHandle.ended(slot, finished ? CoroutineFrame.FINISHED_STATUS : CoroutineFrame.CANCELLED);
    }

    /// Takes `live`, the suspended coroutines a restore or a reload rebuilt, in start order, as its list, with the
    /// clock `savedClock` and the tick `savedTick` (design 6.4): gives each its start sequence number, from 0 in
    /// list order, counts it against its starting module, and joins it to the waiters of the coroutine it waits
    /// for, so that the waiters of each are in start order, as the VM's are (6.1). The coroutines it held before
    /// are dropped: a restoring VM has none, and a reload's round trip rebuilt each one the reload keeps. While a
    /// journal is open, a reload's, it records the list and notes the coroutines taken as created, so that a
    /// rollback puts the list back and discards them.
    public void restore(double savedClock, long savedTick, List<CoroutineFrame> live) {
        recordListChange();
        clearRepairWork();
        var open = journal;
        var restored = new CoroutineFrame[Math.max(INITIAL_CAPACITY, live.size())];
        counts.restore(new int[0]);
        for (var index = 0; index < live.size(); index++) {
            var frame = live.get(index);
            restored[index] = frame;
            frame.setStartSequence(index);
            counts.activated(frame.startingModule());
            if (open != null) {
                open.created(frame);
            }
        }
        frames = restored;
        size = live.size();
        nextSequence = live.size();
        clock = savedClock;
        tick = savedTick;
        for (var frame : live) {
            frame.restoreWaiter();
        }
    }

    /// Returns a description of the clock, the tick, the counts and each coroutine of the list, in start order,
    /// which two schedulers in the same state share; for the checks of tests.
    public String describe() {
        var text = new StringBuilder();
        text.append("clock ")
                .append(clock)
                .append(", tick ")
                .append(tick)
                .append(", next ")
                .append(nextSequence);
        text.append(", counts ").append(Arrays.toString(counts.copy()));
        for (var index = 0; index < size; index++) {
            text.append('\n');
            frames[index].describeTo(text);
        }
        return text.toString();
    }

    /// Calls a resume slot's target, `(FunctionValue, CoroutineFrame)int`, on a frame, the function value `null`,
    /// which a resume method ignores: a proxy of `MethodHandles.exactInvoker`, so that no Java code of the engine
    /// catches what a resume lets out.
    public interface Resumer {

        /// Calls `target` on `frame` and returns what it returns: [CoroutineFrame#SUSPENDED] or
        /// [CoroutineFrame#FINISHED].
        int resume(MethodHandle target, CoroutineFrame frame);
    }
}
