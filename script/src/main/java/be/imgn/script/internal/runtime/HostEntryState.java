package be.imgn.script.internal.runtime;

import static java.util.Objects.requireNonNull;

import be.imgn.script.ScriptFunction;
import be.imgn.script.ScriptTrap;
import be.imgn.script.TrapKind;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.runtime.support.DispatchStack;
import be.imgn.script.internal.runtime.support.Meter;
import be.imgn.script.internal.runtime.support.PinStack;
import be.imgn.script.internal.runtime.support.ReturnRegisters;
import java.util.Arrays;
import java.util.List;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/// The state of one VM that its host entries ([HostEntry]) keep consistent (milestone 4 design 7.4, milestone 5
/// design 8.6): its return registers, its pin stack, whether its counts are dirty, how deeply host entries are
/// nested on its thread, whether a save or a restore is using the VM (milestone 7 design 3.2), and whether a
/// restore failed in it, which leaves it unusable (design 10.3).
///
/// In a metered engine (milestone 8 design MT2, CD4) it also holds the VM's [Meter]: the outermost entry grants it a
/// share, and every entry records the meter's depth beside the pin stack's and restores it however it ends. A
/// counted `call depth exceeded` trap is an ordinary trap; only one whose cause is a [StackOverflowError] marks the
/// counts dirty.
///
/// A transaction (milestone 8 design 10) is one more level of nesting: [#beginTransaction()] recounts dirty counts,
/// grants the share and nests, so the action's calls are nested entries that neither recount nor grant, and it locks
/// the modules, definitions and limits ([Lock#TRANSACTION]) until [#endTransaction()]. The entry path itself never
/// tests whether a transaction runs.
///
/// A throwable leaving a host entry may have crossed script frames without running their cleanup, leaving counts too
/// high (design 2.3, R8): the entry marks the counts **dirty**, and the next outermost entry recounts them from the
/// VM's roots before it runs anything. An ordinary trap leaves them exact: the cleanup handler of every script frame
/// it crossed released the frame's counted references.
///
/// It holds the VM's watches once the host watches a value (milestone 9 design 3.3): the outermost host entry
/// delivers their changes last, as it exits, however it ends, and so do the host's writes outside a call and the
/// batch operations, which deliver nothing from the entries they run but once at their end. Used on the VM's thread
/// only.
final class HostEntryState {

    /// The nesting of host entries the meter's recorded depths have room for before they grow.
    private static final int INITIAL_NESTING = 8;

    /// The refusal of every use of the VM while it is saved, restored or reloaded.
    private static final String EXCLUSIVE_REFUSAL = "the VM cannot be used while it is saved, restored or reloaded";

    /// Finds the caller of an entry that a throwable leaves, past the hidden frames of its method handles.
    private static final StackWalker CALLERS = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);

    private final ReturnRegisters registers;
    private final PinStack pinStack;
    private final Supplier<List<VmCounts.Root>> roots;

    /// The VM's running event dispatches (milestone 8 design ED2).
    private final DispatchStack dispatches;

    /// The VM's fault counts (milestone 8 design FI1), `null` for the state of a host entry outside any VM.
    private final @Nullable ModuleFaults faults;

    /// The VM's meter, `null` in an unmetered VM (milestone 8 design MT1).
    private final @Nullable Meter meter;

    /// The meter's depth each running host entry found, by its nesting: the entries of a thread end in the reverse
    /// order of their starts.
    private int[] meterDepths;

    /// The VM's size when the VM became exclusive ([#setExclusive(boolean)]), in a metered VM.
    private long sizeBeforeExclusive;
    private boolean countsDirty;

    /// What repairs the scheduler's coroutines and rebuilds its per-module counts, which [#recount()] runs first.
    private final Runnable recountCoroutines;
    private int nesting;

    /// Why the VM's modules and definitions cannot change, `null` while they can: a restore past its first phase or a
    /// reload past its first (milestone 7 design 3.2, SP3), or a transaction (milestone 8 design TX2).
    private @Nullable Lock lock;

    /// Why every use of the VM is refused, `null` while none is: the failure that left it unusable (milestone 7
    /// design 10.3), or [#EXCLUSIVE_REFUSAL] while it is saved or a restore is in its first phase (design 3.2,
    /// SP3). One field, so that the check of every host entry and handle reads one (milestone 9 design 9, P3).
    private @Nullable String refusal;

    /// Whether [#refusal] is a failure, which nothing clears, rather than the VM being exclusive.
    private boolean failed;

    /// The VM's watches (milestone 9 design 3.3), `null` until the first watch: an unwatched VM pays one null test
    /// per outermost host operation.
    private @Nullable Watches watches;

    /// How many batch operations run ([#beginBatch()]), which deliver once, at their end.
    private int batches;

    /// What ends a batch operation, shared by all of them.
    private final Batch batchEnd = new Batch(this);

    /// Finds the units of the VM by their loaders' names, for the frames of a `call depth exceeded` trap made from
    /// a stack overflow (design 5.6); none until the VM sets it ([#findUnitsWith]).
    private ScriptStacks.Units units = _ -> null;

    /// Creates the state of a VM whose return registers are `registers`, whose pin stack is `pinStack`, and whose
    /// counted references outside storages `roots` lists when a recount asks.
    HostEntryState(ReturnRegisters registers, PinStack pinStack, Supplier<List<VmCounts.Root>> roots) {
        this(registers, pinStack, roots, null, new DispatchStack(), null);
    }

    /// Creates the state of a VM as [#HostEntryState(ReturnRegisters, PinStack, Supplier)] does, whose meter is
    /// `meter`, `null` in an unmetered VM, whose dispatches keep their state in `dispatches`, and whose traps
    /// leaving its host entries `faults` counts.
    HostEntryState(
            ReturnRegisters registers,
            PinStack pinStack,
            Supplier<List<VmCounts.Root>> roots,
            @Nullable Meter meter,
            DispatchStack dispatches,
            @Nullable ModuleFaults faults) {
        this(registers, pinStack, roots, meter, dispatches, faults, () -> {});
    }

    /// Creates the state of a VM as [#HostEntryState(ReturnRegisters, PinStack, Supplier, Meter, DispatchStack,
    /// ModuleFaults)] does, whose recount also runs `recountCoroutines`, which rebuilds the scheduler's per-module
    /// counts of live coroutines (milestone 10 design 7.2).
    HostEntryState(
            ReturnRegisters registers,
            PinStack pinStack,
            Supplier<List<VmCounts.Root>> roots,
            @Nullable Meter meter,
            DispatchStack dispatches,
            @Nullable ModuleFaults faults,
            Runnable recountCoroutines) {
        this.recountCoroutines = recountCoroutines;
        this.registers = registers;
        this.pinStack = pinStack;
        this.roots = roots;
        this.dispatches = dispatches;
        this.faults = faults;
        this.meter = meter;
        this.meterDepths = new int[meter != null ? INITIAL_NESTING : 0];
    }

    /// Makes `units` find the units of the VM for the traps its host entries make from a stack overflow. Set before
    /// any entry is made.
    void findUnitsWith(ScriptStacks.Units units) {
        this.units = units;
    }

    /// Returns what finds the units of the VM by their loaders' names.
    ScriptStacks.Units units() {
        return units;
    }

    ReturnRegisters registers() {
        return registers;
    }

    PinStack pinStack() {
        return pinStack;
    }

    DispatchStack dispatches() {
        return dispatches;
    }

    /// Returns the VM's meter, `null` in an unmetered VM.
    @Nullable
    Meter meter() {
        return meter;
    }

    /// Returns the VM's timer, `null` in a VM of an untimed engine (milestone 9 design 4.3): its dispatches' timer,
    /// whether the VM's timing is on or off.
    @Nullable
    Timer timer() {
        return dispatches.vmTimer();
    }

    /// Returns the VM's timer while its timing is on, `null` while it is off or in a VM of an untimed engine.
    @Nullable
    Timer activeTimer() {
        return dispatches.timer();
    }

    /// Turns the VM's timing on, or off if `on` is `false`, between calls: the timer's guard and its dispatches.
    void setTiming(boolean on) {
        dispatches.setTiming(on);
    }

    /// Returns whether the counts may be too high, until the next outermost host entry recounts them.
    boolean countsDirty() {
        return countsDirty;
    }

    /// Returns how many host entries are running on the VM's thread.
    int nesting() {
        return nesting;
    }

    /// Enters a host entry of an unmetered VM: if it is the outermost and the counts are dirty, recounts them
    /// first; then counts the entry. Returns the depth of the pin stack, to which the entry unwinds if a throwable
    /// leaves it. The entry is counted last, so that a recount leaves nothing to undo.
    int enter() {
        requireUsable();
        if (nesting == 0 && countsDirty) {
            recount();
        }
        nesting++;
        return pinStack.depth();
    }

    /// Enters a host entry of a metered VM, whose call's budget goes to the module `owner`, `null` for none, as
    /// [#enter()] does, and between the recount and the count, grants a share if it is the outermost (milestone 8
    /// design MT2), adds the entry's depth (CD2) and records the depth it found, which
    /// [#exitMetered(Throwable)] restores. A depth trap leaves nothing to undo.
    int enterMetered(@Nullable String owner) {
        var current = requireNonNull(meter, "the meter of a metered VM");
        requireUsable();
        if (nesting == 0 && countsDirty) {
            recount();
        }
        if (nesting == 0) {
            current.grant(owner);
        }
        var found = current.enterHost();
        if (nesting == meterDepths.length) {
            meterDepths = Arrays.copyOf(meterDepths, nesting * 2);
        }
        meterDepths[nesting] = found;
        nesting++;
        return pinStack.depth();
    }

    /// Enters the host entry of a host raise of a metered VM, as [#enterMetered(String)] does, the call's budget
    /// going to no module, and sets the flag that makes the raise's dispatch grant a share to each module whose
    /// handlers it runs (milestone 8 design ED2) if it is the outermost entry or one a transaction's action makes
    /// directly.
    int enterRaise() {
        // Reads `Lock` only once a lock is set, which initialised it: no raise initialises a class (16.3).
        var grant = nesting == 0 || (nesting == 1 && lock != null && lock == Lock.TRANSACTION);
        var depth = enterMetered(null);
        dispatches.setGrant(grant);
        return depth;
    }

    /// Checks that the VM may be used: that no restore failed in it (milestone 7 design 10.3), and that it is not
    /// being saved or in the first phase of a restore (design 3.2, SP3), when codecs and the migration hook run,
    /// which may not call it.
    ///
    /// @throws IllegalStateException if it may not
    void requireUsable() {
        var reason = refusal;
        if (reason != null) {
            throw new IllegalStateException(reason);
        }
    }

    /// Checks that no restore failed in the VM (milestone 7 design 10.3).
    ///
    /// @throws IllegalStateException if one did
    void requireNotFailed() {
        var reason = refusal;
        if (failed && reason != null) {
            throw new IllegalStateException(reason);
        }
    }

    /// Returns whether the VM is being saved or a restore is in its first phase (milestone 7 design 3.2, SP3), in a
    /// VM in which no restore failed.
    private boolean exclusive() {
        return !failed && refusal != null;
    }

    /// Checks that the VM's modules and definitions may change: that it is usable, and no restore or reload is past
    /// its first phase (milestone 7 design 3.2, SP3) and no transaction runs (milestone 8 design TX2).
    ///
    /// @throws IllegalStateException if they may not, naming why
    void requireDefinitionsUnlocked() {
        requireUsable();
        var current = lock;
        if (current != null) {
            throw new IllegalStateException(current.definitionsRefusal);
        }
    }

    /// Checks that the VM's limits may change (milestone 8 design TX2, AL7): that it is usable, and no restore or
    /// reload is past its first phase and no transaction runs, any of which may roll the VM back.
    ///
    /// @throws IllegalStateException if they may not, naming why
    void requireLimitsUnlocked() {
        requireUsable();
        var current = lock;
        if (current != null) {
            throw new IllegalStateException(current.limitsRefusal);
        }
    }

    /// Locks the VM's modules, definitions and limits for `reason`, or unlocks them when it is `null` (milestone 7
    /// design 3.2, SP3; milestone 8 design TX2).
    void setDefinitionsLocked(@Nullable Lock reason) {
        lock = reason;
    }

    /// Begins a transaction (milestone 8 design TX1, TX2, MT2): checks that the VM is between calls and nothing
    /// else uses it, recounts the counts if they are dirty, as an outermost host entry would, grants a share in a
    /// metered VM, and counts the transaction as a host entry, so that the entries its action makes are nested
    /// ones, which share its share and never recount; then locks the modules, definitions and limits. So no host
    /// entry tests whether a transaction runs: it is one more level of nesting.
    ///
    /// @throws IllegalStateException if a call, a transaction, a save, a restore or a reload is running
    void beginTransaction() {
        requireNotFailed();
        if (nesting > 0 || exclusive() || lock != null) {
            throw new IllegalStateException("a transaction can start only between calls");
        }
        recountIfDirty();
        if (meter != null) {
            meter.grant(null);
        }
        nesting++;
        lock = Lock.TRANSACTION;
    }

    /// Ends the transaction [#beginTransaction()] began, however it ends.
    void endTransaction() {
        lock = null;
        nesting--;
    }

    /// Checks that no transaction runs (milestone 8 design TX2).
    ///
    /// @throws IllegalStateException with `message` if one does
    void requireNoTransaction(String message) {
        if (lock == Lock.TRANSACTION) {
            throw new IllegalStateException(message);
        }
    }

    /// Marks the VM unusable (milestone 7 design 10.3): every later use throws an [IllegalStateException] with
    /// `message`.
    void markFailed(String message) {
        refusal = message;
        failed = true;
    }

    /// Returns whether the VM is unusable; for the checks of tests.
    boolean failed() {
        return failed;
    }

    /// Recounts the counts from the VM's roots, dirty or not: what a restore does once the restored state is
    /// attached, since the objects it built hold the counts of new objects (milestone 7 design V8). In a metered
    /// VM, the walk sets the VM's size too (milestone 8 design VS5). First, the scheduler repairs its coroutines
    /// and rebuilds its per-module counts of live coroutines from its list, since a throwable may leave an end
    /// halfway (milestone 10 design 3.3): the walk then counts the state the repair left.
    void recount() {
        recountCoroutines.run();
        var walked = VmCounts.recount(roots.get());
        countsDirty = false;
        if (meter != null) {
            meter.resetSize(walked);
        }
    }

    /// Returns the VM's size in a metered VM, 0 in an unmetered one, which keeps none.
    long meteredSize() {
        return meter != null ? meter.size() : 0;
    }

    /// Sets the VM's size to `size` in a metered VM: what a transaction's rollback does (milestone 8 design TX4).
    void setSize(long size) {
        if (meter != null) {
            meter.resetSize(size);
        }
    }

    /// Returns the VM's size (milestone 8 design 7): the meter's in a metered VM, the walk's otherwise.
    long size() {
        return meter != null ? meter.size() : VmCounts.size(roots.get());
    }

    /// Checks that the VM is between calls (milestone 7 design 3.2, SP1): that no host entry runs on its thread
    /// and it is not being saved.
    ///
    /// @throws IllegalStateException with `message` if it is not
    void requireBetweenCalls(String message) {
        requireNotFailed();
        if (nesting > 0 || exclusive()) {
            throw new IllegalStateException(message);
        }
    }

    /// Ends a restore or a reload, once its new initialisers ran, or a failed installation between calls:
    /// recounts the counts if they are dirty, as the next outermost host entry would, and sets a metered VM's size
    /// by the walk otherwise (milestone 8 design VS2, plan amendment 4.5), since the cells and temporaries they
    /// added or dropped are not all accounted.
    void settle() {
        if (countsDirty) {
            recount();
        } else if (meter != null) {
            meter.resetSize(VmCounts.size(roots.get()));
        }
    }

    /// Recounts the counts if they are dirty, as the next outermost host entry would (milestone 5 design 2.3,
    /// R8).
    void recountIfDirty() {
        if (countsDirty) {
            recount();
        }
    }

    /// Marks the VM in use by a save, or no longer, `inUse` saying which: while it is, every use is refused. In a
    /// metered VM, the VM's maximum size is suspended meanwhile, since the first phase of a restore or a reload
    /// builds the objects of a save, which the walk counts once they are attached (milestone 8 design VS4): if the
    /// size changed meanwhile, the walk sets it when the phase ends, the objects built not being state yet.
    void setExclusive(boolean inUse) {
        if (!failed) {
            refusal = inUse ? EXCLUSIVE_REFUSAL : null;
        }
        if (meter == null) {
            return;
        }
        if (inUse) {
            sizeBeforeExclusive = meter.size();
            meter.suspendSizeCap();
        } else {
            meter.resetSize(meter.size() == sizeBeforeExclusive ? sizeBeforeExclusive : VmCounts.size(roots.get()));
        }
    }

    /// Leaves a host entry of an unmetered VM, however it ends, `thrown` being what leaves it, `null` if it returned;
    /// then, if it was the outermost, delivers the changes of watched values ([#deliverIfWatched(Throwable)]).
    void exit(@Nullable Throwable thrown) {
        nesting--;
        deliverIfWatched(thrown);
    }

    /// Leaves a host entry of a metered VM, however it ends, `thrown` being what leaves it, `null` if it returned:
    /// restores the meter's depth the entry found (CD4), then delivers as [#exit(Throwable)] does.
    void exitMetered(@Nullable Throwable thrown) {
        nesting--;
        dispatches.setGrant(false);
        requireNonNull(meter, "the meter of a metered VM").restoreDepth(meterDepths[nesting]);
        deliverIfWatched(thrown);
    }

    /// Delivers the changes of watched values ([Watches#deliver(Throwable)]) at the end of an outermost host
    /// operation (milestone 9 design 3.2): unless the VM has no watch, a host entry or a transaction runs, a batch
    /// operation runs ([#beginBatch()]), or the VM is unusable, saved, restored or reloaded. `thrown` is
    /// what leaves the operation, `null` if it returned: a listener's exception is then added to it as suppressed.
    void deliverIfWatched(@Nullable Throwable thrown) {
        var current = watches;
        if (current != null && nesting == 0 && batches == 0 && refusal == null) {
            current.deliver(thrown);
        }
    }

    /// Begins a batch operation (milestone 9 design 3.2): an installation, a batch of them, a reload, a restore or a
    /// transaction, whose host entries deliver nothing; closing what it returns ends it, and delivers if no other
    /// batch runs. A listener's exception thrown by the close is suppressed in the operation's own throwable,
    /// if one leaves the `try` that closes it.
    Batch beginBatch() {
        batches++;
        return batchEnd;
    }

    private void endBatch() {
        batches--;
        deliverIfWatched(null);
    }

    /// Returns the VM's watches, `null` until the first watch.
    @Nullable
    Watches watches() {
        return watches;
    }

    /// Gives the VM its watches, at its first watch.
    void setWatches(Watches newWatches) {
        watches = newWatches;
    }

    /// Handles `throwable` leaving the innermost host entry, which found the pin stack at `depth`, as
    /// [#abandon(Throwable, int)] does, pops the records of the dispatches it left (milestone 8 design ED2), and
    /// counts it as a fault if it is a trap that leaves script control here first (FI1). A trap notes that it left
    /// an entry (design 5.6), and names `function`, the function the entry runs, as its entry point, unless it is
    /// `null` or the trap names one already.
    void abandonEntry(Throwable throwable, int depth, @Nullable ScriptFunction function) {
        abandon(throwable, depth);
        if (throwable instanceof ScriptTrap trap) {
            if (ScriptStacks.isHostCalling(CALLERS.getCallerClass())) {
                ApiAccess.factory().noteEntryLeft(trap);
            }
            if (function != null) {
                ApiAccess.factory().noteEntryPoint(trap, function);
            }
        }
        if (faults != null && throwable instanceof ScriptTrap trap) {
            faults.count(trap);
        }
        dispatches.unwindEntry(nesting, !isOrdinaryTrap(throwable));
    }

    /// Handles `throwable` leaving a host entry that found the pin stack at `depth`: clears the reference registers,
    /// undoes the pin-stack entries of the calls it left, and marks the counts dirty unless it is an ordinary trap,
    /// which every script frame it crossed released its counted references for.
    void abandon(Throwable throwable, int depth) {
        if (!isOrdinaryTrap(throwable)) {
            countsDirty = true;
        }
        registers.clearReferences();
        pinStack.unwindTo(depth);
    }

    /// Returns whether `throwable` is a trap that the cleanup handlers of the script frames it crossed caught
    /// and rethrew: any trap but the `call depth exceeded` of the fallback, caused by a [StackOverflowError] that
    /// no handler catches. A metered VM's counted depth trap is raised at a function's entry, before its frame
    /// holds anything (milestone 8 design CD5): an ordinary trap.
    private static boolean isOrdinaryTrap(Throwable throwable) {
        return throwable instanceof ScriptTrap trap
                && !(trap.kind() == TrapKind.CALL_DEPTH_EXCEEDED && trap.getCause() instanceof StackOverflowError);
    }

    /// The end of a batch operation ([#beginBatch()]), for a `try` with resources. A final class rather than a lambda
    /// behind an interface: C2 compiled the empty transaction around that interface call 15% slower (milestone 9
    /// benchmarks).
    static final class Batch implements AutoCloseable {

        private final HostEntryState state;

        private Batch(HostEntryState state) {
            this.state = state;
        }

        /// Ends the batch operation, and delivers if no other runs.
        @Override
        public void close() {
            state.endBatch();
        }
    }

    /// Why the VM's modules, definitions and limits cannot change, with the refusal of each.
    enum Lock {
        /// A restore is past its first phase (milestone 7 design 3.2, SP3).
        RESTORE(
                "the VM's modules and definitions cannot change during a restore or reload",
                "the VM's limits cannot change during a restore"),
        /// A reload is past its first phase (milestone 7 design 11.5).
        RELOAD(
                "the VM's modules and definitions cannot change during a restore or reload",
                "the VM's limits cannot change during a reload"),
        /// A transaction's action runs (milestone 8 design TX2).
        TRANSACTION(
                "the VM's modules and definitions cannot change during a transaction",
                "the VM's limits cannot change during a transaction");

        private final String definitionsRefusal;
        private final String limitsRefusal;

        Lock(String definitionsRefusal, String limitsRefusal) {
            this.definitionsRefusal = definitionsRefusal;
            this.limitsRefusal = limitsRefusal;
        }
    }
}
