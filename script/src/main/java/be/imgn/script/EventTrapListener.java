package be.imgn.script;

/// Receives the traps of event handlers, so that a trap in one handler does not stop the others unless the host
/// asks ([Vm#setEventTrapListener(EventTrapListener)]).
///
/// The VM calls it on its own thread, once per handler that traps, after the handler's frames are unwound: the
/// trap's module ([ScriptTrap#moduleName()]) is that of the handler's code. Returning continues the dispatch
/// with the next handler. Throwing stops it: the exception leaves the raise, a [ScriptTrap] as it is; any other
/// exception reaches a script that raised the event as a `java exception` trap at the line of its raise, and a
/// host that raised it unchanged.
///
/// @since 0.1.0
@FunctionalInterface
public interface EventTrapListener {

    /// Called when a handler of the event `eventPath` traps.
    ///
    /// @param eventPath the event's path, such as `entityHit` or `player.enteredArea`
    /// @param trap the handler's trap
    /// @since 0.1.0
    void handlerTrapped(String eventPath, ScriptTrap trap);
}
