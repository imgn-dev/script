package be.imgn.script.internal.runtime.support;

/// The starter of coroutines of one module (milestone 10 design 4.1, 7.2): the linkage entry through which the
/// module's code, and the console lines in its scope, start coroutines, so that each coroutine is counted against
/// the module whose code started it, whatever module declares its function. The start method of a coroutine
/// function takes it first.
///
/// Each module has two: one for `start f(args)`, whose coroutine drops its result when it finishes, since no one
/// can take it, and an **owning** one for `wait f(args)`, whose coroutine, the waiter's owned child, keeps its
/// result until the waiter takes it (design 4.6).
///
/// Used on the VM's thread only.
public final class CoroutineStarter {

    private final Scheduler scheduler;
    private final int moduleIndex;
    private final boolean owning;

    /// Creates the starter of the module of index `moduleIndex` in the VM whose scheduler is `scheduler`, `owning`
    /// for the one of `wait f(args)`.
    public CoroutineStarter(Scheduler scheduler, int moduleIndex, boolean owning) {
        this.scheduler = scheduler;
        this.moduleIndex = moduleIndex;
        this.owning = owning;
    }

    /// Creates a coroutine of the function whose resume slot is `resumeSlot`, whose result has `resultInts`,
    /// `resultFloats`, `resultLongs` and `resultReferences` scalars of each kind, which the start method then fills
    /// with its parameters and passes to [#start(CoroutineFrame)].
    ///
    /// @throws IllegalStateException if a reload's journal is open
    /// @throws be.imgn.script.ScriptTrap `too many coroutines`, `allocation budget exceeded` or `vm size
    ///     exceeded`, before anything changed
    public CoroutineFrame create(
            FunctionSlot resumeSlot, int resultInts, int resultFloats, int resultLongs, int resultReferences) {
        return scheduler.create(
                resumeSlot, moduleIndex, resultInts, resultFloats, resultLongs, resultReferences, owning);
    }

    /// Runs `frame` until its first suspension or its end, and returns its handle: what `start` yields.
    ///
    /// @throws be.imgn.script.ScriptTrap what its first run throws, the coroutine then ended
    public CoroutineHandle start(CoroutineFrame frame) {
        return scheduler.start(frame);
    }
}
