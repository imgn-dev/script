package be.imgn.script.internal.runtime;

import be.imgn.script.ScriptTrap;
import be.imgn.script.TrapKind;
import be.imgn.script.internal.ApiAccess;

/// The fallback that turns runaway recursion into a trap where the call depth is not counted (design 4): in an
/// unmetered engine, and in a metered one whose thread stack is smaller than its limit assumes or whose host code
/// recurses between two entries (milestone 8 design CD6). A [StackOverflowError] raised by script code is caught
/// where the VM enters script code, after the stack has unwound, and becomes a [TrapKind#CALL_DEPTH_EXCEEDED] trap.
final class CallDepth {

    private CallDepth() {}

    /// Returns the trap for `overflow`; its script stack trace is the overflow's, the positions of its frames
    /// those of the units `units` finds (design 5.6).
    static ScriptTrap trap(StackOverflowError overflow, ScriptStacks.Units units) {
        return ApiAccess.factory().newScriptTrap(TrapKind.CALL_DEPTH_EXCEEDED, overflow, units);
    }
}
