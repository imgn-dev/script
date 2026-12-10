package be.imgn.script.internal.semantics;

/// Finds the `break` and `continue` statements of a loop in its lowered body.
///
/// The binder records whether a loop has a reachable `break` or `continue` ([LoopTarget]) by the rules of design 4,
/// which do not know which arms of a `match` its patterns can reach. Lowering leaves out the code no path reaches,
/// such as an arm after an arm that covers it, so a jump left in the lowered body is reachable, and one the binder
/// counted may be gone.
public final class LoopJumps {

    private LoopJumps() {}

    /// Returns whether the lowered `body` holds a `break` out of the loop `target`.
    public static boolean breaksOut(BoundBlock body, LoopTarget target) {
        return holdsJump(body, target, true);
    }

    /// Returns whether the lowered `body` holds a `continue` of the loop `target`.
    public static boolean continues(BoundBlock body, LoopTarget target) {
        return holdsJump(body, target, false);
    }

    private static boolean holdsJump(BoundBlock body, LoopTarget target, boolean isBreak) {
        var found = new boolean[1];
        var walker = new BoundTreeWalker(
                statement -> {
                    switch (statement) {
                        case BoundStatement.Break jump when isBreak && jump.target() == target -> found[0] = true;
                        case BoundStatement.Continue jump when !isBreak && jump.target() == target -> found[0] = true;
                        default -> {
                            // Not a jump of the loop.
                        }
                    }
                },
                _ -> {});
        walker.walk(new BoundStatement.BlockStatement(body));
        return found[0];
    }
}
