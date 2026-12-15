package be.imgn.script.internal.semantics;

import java.util.ArrayList;
import java.util.HashSet;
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

    /// Returns whether the lowered `body` of a loop holds a jump that leaves the loop before its last iteration: a
    /// `return`, or a `break` out of it or out of a loop around it. A `break` of a loop the body holds leaves only
    /// that loop; a lambda's body is a function of its own, which the walk does not enter.
    public static boolean leavesEarly(BoundBlock body) {
        var inner = new HashSet<LoopTarget>();
        var breaks = new ArrayList<LoopTarget>();
        var returns = new boolean[1];
        var walker = new BoundTreeWalker(
                statement -> {
                    switch (statement) {
                        case BoundStatement.Looping loop -> inner.add(loop.target());
                        case BoundStatement.Break jump -> breaks.add(jump.target());
                        case BoundStatement.Return _ -> returns[0] = true;
                        default -> {
                            // Neither a loop nor a jump out of one.
                        }
                    }
                },
                _ -> {});
        walker.walk(new BoundStatement.BlockStatement(body));
        return returns[0] || !inner.containsAll(breaks);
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
