package be.imgn.script.internal.lowering;

import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.LocalVariable.LocalKind;

/// What lowering may assume about an expression when it moves or repeats its evaluation (milestone 4 design 7.5).
final class Purity {

    private Purity() {}

    /// Returns whether `expression` is pure: it has no effect, and no other expression can change its value. A
    /// literal, a folded constant (a literal too), and a read of a `let` variable, a parameter or a hidden variable
    /// are; a read of a `var` is not, since an expression evaluated later may assign it.
    static boolean isPure(BoundExpression expression) {
        return switch (expression) {
            case BoundExpression.Literal _ -> true;
            case BoundExpression.LocalRead read -> isImmutable(read.variable().kind());
            default -> false;
        };
    }

    /// Returns whether evaluating `expression` has no effect, so that leaving it out changes nothing: a literal, or a
    /// read of any local variable, of a module variable's cell, of the cell of a global variable's scalar or of a
    /// host array's storage.
    static boolean hasNoEffect(BoundExpression expression) {
        return isLocalReadOrLiteral(expression)
                || expression instanceof BoundExpression.ModuleVariableRead
                || expression instanceof BoundExpression.GlobalScalarRead
                || expression instanceof BoundExpression.HostArrayRead;
    }

    /// Returns whether `expression` is a literal or a read of any local variable: its code is a constant or a local
    /// load, all that may lie between a register write and the return that follows it (milestone 4 design 7.4).
    static boolean isLocalReadOrLiteral(BoundExpression expression) {
        return expression instanceof BoundExpression.Literal || expression instanceof BoundExpression.LocalRead;
    }

    private static boolean isImmutable(LocalKind kind) {
        return kind == LocalKind.LET
                || kind == LocalKind.PARAMETER
                || kind == LocalKind.CAPTURE
                || kind == LocalKind.HIDDEN
                || kind == LocalKind.OWNED
                || kind == LocalKind.PIN_DEPTH;
    }
}
