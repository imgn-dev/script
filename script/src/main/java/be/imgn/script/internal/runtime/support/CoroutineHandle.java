package be.imgn.script.internal.runtime.support;

import org.jspecify.annotations.Nullable;

/// The scripts' `Coroutine` handle (milestone 10 design 2.5, 4.1): what `start f(args)` yields, a script value
/// whose copies refer to the same coroutine, which the VM's [Scheduler], not the handle, holds while it lives.
///
/// It holds the resume slot of the coroutine's function, which names it for inspection and saves, how it ended,
/// and, until it ended, its [CoroutineFrame], its run state: the frame goes at the end, unless it holds a result
/// its owner can still take, and then once the owner took or released it. So an ended handle is a constant object
/// of 24 bytes of heap (with compressed references), however large its function's frame was. The frame keeps it in
/// step: a rollback that undoes an end gives it its frame back (design 7.4).
///
/// Generated code calls [#done()] and [#cancel()], the handle's members, as the compiler-runtime allowlist lists
/// them, and passes it to [CoroutineFrame#join(int, CoroutineHandle, boolean)].
///
/// Used on the VM's thread only. No static initialiser, no lambda, no string concatenation, as everywhere in this
/// package.
public final class CoroutineHandle {

    /// The resume slot of its coroutine's function (design 4.1).
    private final FunctionSlot resumeSlot;

    /// Its coroutine's run state while it lives, and while it holds a result its owner can take; `null` after.
    private @Nullable CoroutineFrame frame;

    /// How its coroutine ended: finished, cancelled or trapped, [CoroutineFrame#RUNNING] while it lives.
    private int status;

    /// Creates the handle of `frame`, a coroutine that lives, of the function whose resume slot is `resumeSlot`.
    CoroutineHandle(FunctionSlot resumeSlot, @Nullable CoroutineFrame frame) {
        this.resumeSlot = resumeSlot;
        this.frame = frame;
    }

    /// Returns a handle of a coroutine of the function whose resume slot is `resumeSlot`, which ended with the
    /// status `endStatus` and keeps no frame.
    static CoroutineHandle ended(FunctionSlot resumeSlot, int endStatus) {
        var handle = new CoroutineHandle(resumeSlot, null);
        handle.status = endStatus;
        return handle;
    }

    /// Returns whether its coroutine has ended: finished, cancelled or trapped (`c.done`).
    public boolean done() {
        return status >= CoroutineFrame.FINISHED_STATUS;
    }

    /// Ends its coroutine if it has not ended (`c.cancel()`, design 2.5): a suspended coroutine ends at once, and
    /// so do, through the cascade of its end, its waiters and its owned child; a running one ends at its next
    /// suspension or return.
    public void cancel() {
        var live = frame;
        if (live != null && !done()) {
            live.cancel();
        }
    }

    /// Returns whether its coroutine finished: its body returned.
    public boolean isFinished() {
        return status == CoroutineFrame.FINISHED_STATUS;
    }

    /// Returns the resume slot of its coroutine's function.
    public FunctionSlot resumeSlot() {
        return resumeSlot;
    }

    /// Returns its coroutine's run state: `null` once it ended, unless it holds a result its owner can take.
    public @Nullable CoroutineFrame frame() {
        return frame;
    }

    /// Returns how its coroutine ended, [CoroutineFrame#RUNNING] while it lives.
    int status() {
        return status;
    }

    /// Sets how its coroutine ended, [CoroutineFrame#RUNNING] while it lives, and its run state, `null` once it
    /// needs none: what its frame does at each change of either.
    void set(int endStatus, @Nullable CoroutineFrame runState) {
        status = endStatus;
        frame = runState;
    }
}
