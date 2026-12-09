package be.imgn.script.internal.semantics;

/// Identifies a loop for the `break` and `continue` statements that target it, and records whether one of them can
/// be reached, which reachability needs (design 4: a loop without a condition completes normally only through a
/// reachable `break`).
///
/// Compared by identity: the code generator maps each target to the labels of its loop.
public final class LoopTarget {

    private boolean hasReachableBreak;
    private boolean hasReachableContinue;

    public boolean hasReachableBreak() {
        return hasReachableBreak;
    }

    public boolean hasReachableContinue() {
        return hasReachableContinue;
    }

    void noteReachableBreak() {
        hasReachableBreak = true;
    }

    void noteReachableContinue() {
        hasReachableContinue = true;
    }
}
