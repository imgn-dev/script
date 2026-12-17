package be.imgn.script.internal.save;

/// An entry of a save's `COROUTINES` section as read and checked (milestone 10 design 6.1, 6.3), without the
/// values of its live set or result, which follow it.
///
/// @param status [SaveFormat#COROUTINE_FINISHED], [SaveFormat#COROUTINE_SUSPENDED], [SaveFormat#COROUTINE_RESULT]
///     or [SaveFormat#COROUTINE_ENDED]
/// @param function the entry of its coroutine function in the schema, for a suspended one or one with a result;
///     -1 otherwise
/// @param startingModule the position of its starting module, for a suspended one; -1 otherwise
/// @param state its state, from 0, for a suspended one
/// @param suspendedTick the tick during which it suspended, for a suspended one
/// @param waitKind [SaveFormat#WAIT_NEXT], [SaveFormat#WAIT_SECONDS], [SaveFormat#WAIT_JOIN] or
///     [SaveFormat#WAIT_TICK], for a suspended one
/// @param deadline the clock at which a wait of [SaveFormat#WAIT_SECONDS] resumes, `+∞` for never
/// @param tickDeadline the tick at which a wait of [SaveFormat#WAIT_TICK] resumes, [Long#MAX_VALUE] for never
/// @param joined the entry a wait of [SaveFormat#WAIT_JOIN] joins; -1 otherwise
/// @param owned whether it owns the entry it joins: the child of its `wait f(args)`
public record SavedCoroutineEntry(
        int status,
        int function,
        int startingModule,
        int state,
        long suspendedTick,
        int waitKind,
        double deadline,
        long tickDeadline,
        int joined,
        boolean owned) {

    /// Returns the entry of a coroutine that finished without a result to keep, or ended otherwise: `status`.
    static SavedCoroutineEntry ended(int status) {
        return new SavedCoroutineEntry(status, -1, -1, 0, 0, SaveFormat.WAIT_NEXT, 0, 0, -1, false);
    }
}
