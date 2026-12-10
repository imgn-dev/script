package be.imgn.script.internal.lowering;

import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.BoundTreeWalker;
import be.imgn.script.internal.semantics.ResultType;

/// The nodes that need an empty operand stack (milestone 4 design 7.5): a Java call or construction that maps
/// exceptions to results, since the handler of a mapped exception resumes with an empty stack (the call a
/// [BoundStatement.MaterialisedCall] makes, which the spilling moves out of value blocks), and every loop, since
/// HotSpot compiles a loop on-stack only when nothing is pending under it.
final class NeedyNodes {

    private NeedyNodes() {}

    /// Returns whether `expression` itself is a Java call or construction that maps exceptions to results.
    static boolean isNeedyCall(BoundExpression expression) {
        var isJavaCall =
                expression instanceof BoundExpression.JavaCall || expression instanceof BoundExpression.JavaNew;
        return isJavaCall && expression.type() instanceof ResultType;
    }

    /// Returns whether `expression` is or holds a needy node, at any depth.
    static boolean contains(BoundExpression expression) {
        if (expression instanceof BoundExpression.Literal || expression instanceof BoundExpression.LocalRead) {
            return false;
        }
        var finder = new Finder();
        finder.walker.walk(expression);
        return finder.found;
    }

    /// Returns whether `statement` is or holds a needy node, at any depth.
    static boolean contains(BoundStatement statement) {
        var finder = new Finder();
        finder.walker.walk(statement);
        return finder.found;
    }

    /// Walks a tree and records whether it met a needy node.
    private static final class Finder {

        private final BoundTreeWalker walker;
        private boolean found;

        Finder() {
            walker = new BoundTreeWalker(this::visit, this::visit);
        }

        private void visit(BoundStatement statement) {
            if (statement instanceof BoundStatement.Looping) {
                found = true;
            }
        }

        private void visit(BoundExpression expression) {
            if (isNeedyCall(expression)) {
                found = true;
            }
        }
    }
}
