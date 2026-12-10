package be.imgn.script.internal.runtime;

import be.imgn.script.ScriptTrap;
import be.imgn.script.TrapKind;
import be.imgn.script.internal.runtime.support.PinStack;
import be.imgn.script.internal.runtime.support.ReturnRegisters;
import java.util.List;
import java.util.function.Supplier;

/// The state of one VM that its host entries ([HostEntry]) keep consistent (milestone 4 design 7.4, milestone 5
/// design 8.6): its return registers, its pin stack, whether its counts are dirty, and how deeply host entries are
/// nested on its thread.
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
        if (nesting == 0 && countsDirty) {
            VmCounts.recount(roots.get());
            countsDirty = false;
        }
        nesting++;
        return pinStack.depth();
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
