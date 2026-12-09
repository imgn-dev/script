package be.imgn.script.internal.runtime;

import be.imgn.script.ScriptTrap;
import be.imgn.script.TrapKind;
import be.imgn.script.internal.ApiAccess;

/// The fallback that turns runaway recursion into a trap until milestone 8 counts call depth (design 4): a
/// [StackOverflowError] raised by script code is caught where the VM enters script code, after the stack has unwound,
/// and becomes a [TrapKind#CALL_DEPTH_EXCEEDED] trap.
final class CallDepth {

    private CallDepth() {}

    /// Returns the trap for `overflow`; its script stack trace is the overflow's.
    static ScriptTrap trap(StackOverflowError overflow) {
        return ApiAccess.factory().newScriptTrap(TrapKind.CALL_DEPTH_EXCEEDED, overflow);
    }
}
