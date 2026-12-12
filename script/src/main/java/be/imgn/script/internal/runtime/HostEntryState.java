package be.imgn.script.internal.runtime;

import be.imgn.script.ScriptTrap;
import be.imgn.script.TrapKind;
import be.imgn.script.internal.runtime.support.PinStack;
import be.imgn.script.internal.runtime.support.ReturnRegisters;
import java.util.List;
import java.util.function.Supplier;

/// The state of one VM that its host entries ([HostEntry]) keep consistent (milestone 4 design 7.4, milestone 5
/// design 8.6): its return registers, its pin stack, whether its counts are dirty, how deeply host entries are
/// nested on its thread, and whether a save is using the VM (milestone 7 design 3.2).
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

    /// Whether the VM is being saved (milestone 7 design 3.2, SP3): every use of the VM is refused meanwhile.
    private boolean exclusive;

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

    /// Checks that the VM may be used: that it is not being saved (milestone 7 design 3.2, SP3), when codecs
    /// run, which may not call it.
    ///
    /// @throws IllegalStateException if it is
    void requireUsable() {
        if (exclusive) {
            throw new IllegalStateException("the VM cannot be used while it is saved, restored or reloaded");
        }
    }

    /// Checks that the VM is between calls (milestone 7 design 3.2, SP1): that no host entry runs on its thread
    /// and it is not being saved.
    ///
    /// @throws IllegalStateException with `message` if it is not
    void requireBetweenCalls(String message) {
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
