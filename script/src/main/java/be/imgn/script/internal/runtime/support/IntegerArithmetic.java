package be.imgn.script.internal.runtime.support;

/// The `i32` operations that can trap (`docs/language/06-expressions.md` 6.2). Generated code calls these instead
/// of emitting `idiv` and `irem` directly, so that division by zero is a [be.imgn.script.ScriptTrap] rather than an
/// `ArithmeticException`. The JIT inlines them.
public final class IntegerArithmetic {

    private IntegerArithmetic() {}

    /// Divides, truncating toward zero; `i32.min / -1` wraps to `i32.min`, as Java's `/` does.
    public static int divide(int dividend, int divisor) {
        if (divisor == 0) {
            throw Traps.integerDivisionByZero();
        }
        return dividend / divisor;
    }

    /// Returns the remainder, with the sign of the dividend, as Java's `%` does.
    public static int remainder(int dividend, int divisor) {
        if (divisor == 0) {
            throw Traps.integerDivisionByZero();
        }
        return dividend % divisor;
    }
}
