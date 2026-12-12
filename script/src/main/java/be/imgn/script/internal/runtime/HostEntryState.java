package be.imgn.script.internal.runtime;

import be.imgn.script.ScriptTrap;
import be.imgn.script.TrapKind;
import be.imgn.script.internal.runtime.support.PinStack;
import be.imgn.script.internal.runtime.support.ReturnRegisters;
import java.util.List;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/// The state of one VM that its host entries ([HostEntry]) keep consistent (milestone 4 design 7.4, milestone 5
/// design 8.6): its return registers, its pin stack, whether its counts are dirty, how deeply host entries are
/// nested on its thread, whether a save or a restore is using the VM (milestone 7 design 3.2), and whether a
/// restore failed in it, which leaves it unusable (design 10.3).
///
/// A throwable leaving a host entry may have crossed script frames without running their cleanup, leaving counts too
/// high (design 2.3, R8): the entry marks the counts **dirty**, and the next outermost entry recounts them from the
/// VM's roots before it runs anything. An ordinary trap leaves them exact: the cleanup handler of every script frame
/// it crossed released the frame's counted references. Used on the VM's thread only.
final class HostEntryState {

    private final ReturnRegisters registers;
    private final PinStack pinStack;
    private final Supplier<List<VmCounts.Root>> roots;
    private boolean countsDirty;
    private int nesting;

    /// Whether the VM is being saved, or a restore is in its first phase (milestone 7 design 3.2, SP3): every use
    /// of the VM is refused meanwhile.
    private boolean exclusive;

    /// Whether a restore is past its first phase (milestone 7 design 3.2, SP3): the VM's modules and definitions
    /// cannot change meanwhile.
    private boolean definitionsLocked;

    /// Why the VM is unusable, `null` while it is usable (milestone 7 design 10.3): every later use throws it.
    private @Nullable String failure;

    /// Creates the state of a VM whose return registers are `registers`, whose pin stack is `pinStack`, and whose
    /// counted references outside storages `roots` lists when a recount asks.
    HostEntryState(ReturnRegisters registers, PinStack pinStack, Supplier<List<VmCounts.Root>> roots) {
        this.registers = registers;
        this.pinStack = pinStack;
        this.roots = roots;
    }

    ReturnRegisters registers() {
        return registers;
    }

    PinStack pinStack() {
        return pinStack;
    }

    /// Returns whether the counts may be too high, until the next outermost host entry recounts them.
    boolean countsDirty() {
        return countsDirty;
    }

    /// Returns how many host entries are running on the VM's thread.
    int nesting() {
        return nesting;
    }

    /// Enters a host entry: if it is the outermost and the counts are dirty, recounts them first; then counts the
    /// entry. Returns the depth of the pin stack, to which the entry unwinds if a throwable leaves it. The entry is
    /// counted last, so that a recount that fails leaves nothing to undo.
    int enter() {
        requireUsable();
        if (nesting == 0 && countsDirty) {
            VmCounts.recount(roots.get());
            countsDirty = false;
        }
        nesting++;
        return pinStack.depth();
    }

    /// Checks that the VM may be used: that no restore failed in it (milestone 7 design 10.3), and that it is not
    /// being saved or in the first phase of a restore (design 3.2, SP3), when codecs and the migration hook run,
    /// which may not call it.
    ///
    /// @throws IllegalStateException if it may not
    void requireUsable() {
        requireNotFailed();
        if (exclusive) {
            throw new IllegalStateException("the VM cannot be used while it is saved, restored or reloaded");
        }
    }

    /// Checks that no restore failed in the VM (milestone 7 design 10.3).
    ///
    /// @throws IllegalStateException if one did
    void requireNotFailed() {
        var reason = failure;
        if (reason != null) {
            throw new IllegalStateException(reason);
        }
    }

    /// Checks that the VM's modules and definitions may change: that it is usable and no restore is past its first
    /// phase (milestone 7 design 3.2, SP3).
    ///
    /// @throws IllegalStateException if they may not
    void requireDefinitionsUnlocked() {
        requireUsable();
        if (definitionsLocked) {
            throw new IllegalStateException(
                    "the VM's modules and definitions cannot change during a restore or reload");
        }
    }

    /// Locks the VM's modules and definitions, or unlocks them, `locked` saying which (milestone 7 design 3.2,
    /// SP3).
    void setDefinitionsLocked(boolean locked) {
        definitionsLocked = locked;
    }

    /// Marks the VM unusable (milestone 7 design 10.3): every later use throws an [IllegalStateException] with
    /// `message`.
    void markFailed(String message) {
        failure = message;
        exclusive = false;
    }

    /// Returns whether the VM is unusable; for the checks of tests.
    boolean failed() {
        return failure != null;
    }

    /// Recounts the counts from the VM's roots, dirty or not: what a restore does once the restored state is
    /// attached, since the objects it built hold the counts of new objects (milestone 7 design V8).
    void recount() {
        VmCounts.recount(roots.get());
        countsDirty = false;
    }

    /// Checks that the VM is between calls (milestone 7 design 3.2, SP1): that no host entry runs on its thread
    /// and it is not being saved.
    ///
    /// @throws IllegalStateException with `message` if it is not
    void requireBetweenCalls(String message) {
        requireNotFailed();
        if (nesting > 0 || exclusive) {
            throw new IllegalStateException(message);
        }
    }

    /// Recounts the counts if they are dirty, as the next outermost host entry would (milestone 5 design 2.3,
    /// R8).
    void recountIfDirty() {
        if (countsDirty) {
            VmCounts.recount(roots.get());
            countsDirty = false;
        }
    }

    /// Marks the VM in use by a save, or no longer, `inUse` saying which: while it is, every use is refused.
    void setExclusive(boolean inUse) {
        exclusive = inUse;
    }

    /// Leaves a host entry, however it ends.
    void exit() {
        nesting--;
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
    /// and rethrew: any trap but `call depth exceeded`, which comes from a [StackOverflowError] that no handler
    /// catches.
    private static boolean isOrdinaryTrap(Throwable throwable) {
        return throwable instanceof ScriptTrap trap && trap.kind() != TrapKind.CALL_DEPTH_EXCEEDED;
    }
}
