package be.imgn.script.internal.runtime.support;

/// The `i32` operations that can trap (`docs/language/06-expressions.md` 6.2): `+`, `-`, `*` and unary `-` trap
/// with `integer overflow` when the exact result does not fit in 32 bits, as `i64` arithmetic does
/// ([LongArithmetic]), and `/` and `%` trap on a zero divisor, `/` also on `i32.min / -1`. Generated code calls
/// these instead of emitting `iadd`, `isub`, `imul`, `ineg`, `idiv` and `irem` directly, so that each failure is a
/// [be.imgn.script.ScriptTrap] rather than a wrong value or an `ArithmeticException`.
///
/// `+`, `-`, `*` and unary `-` use the JDK's exact arithmetic, which the JIT compiles to the plain instruction and a
/// branch on the processor's overflow flag; the `ArithmeticException` it throws on overflow is caught here and never
/// reaches script code. The JIT inlines these methods, and none allocates unless it traps.
public final class IntegerArithmetic {

    private IntegerArithmetic() {}

    /// Returns `left + right`.
    ///
    /// @throws be.imgn.script.ScriptTrap `integer overflow` if the sum does not fit
    public static int add(int left, int right) {
        try {
            return Math.addExact(left, right);
        } catch (ArithmeticException _) {
            throw Traps.integerOverflow();
        }
    }

    /// Returns `left - right`.
    ///
    /// @throws be.imgn.script.ScriptTrap `integer overflow` if the difference does not fit
    public static int subtract(int left, int right) {
        try {
            return Math.subtractExact(left, right);
        } catch (ArithmeticException _) {
            throw Traps.integerOverflow();
        }
    }

    /// Returns `left * right`.
    ///
    /// @throws be.imgn.script.ScriptTrap `integer overflow` if the product does not fit
    public static int multiply(int left, int right) {
        try {
            return Math.multiplyExact(left, right);
        } catch (ArithmeticException _) {
            throw Traps.integerOverflow();
        }
    }

    /// Returns `-operand`.
    ///
    /// @throws be.imgn.script.ScriptTrap `integer overflow` for `i32.min`
    public static int negate(int operand) {
        try {
            return Math.negateExact(operand);
        } catch (ArithmeticException _) {
            throw Traps.integerOverflow();
        }
    }

    /// Divides, truncating toward zero.
    ///
    /// @throws be.imgn.script.ScriptTrap `integer division by zero` if `divisor` is 0, `integer overflow` for
    ///     `i32.min / -1`
    public static int divide(int dividend, int divisor) {
        if (divisor == 0) {
            throw Traps.integerDivisionByZero();
        }
        if (dividend == Integer.MIN_VALUE && divisor == -1) {
            throw Traps.integerOverflow();
        }
        return dividend / divisor;
    }

    /// Returns the remainder, with the sign of the dividend, as Java's `%` does: `i32.min % -1` is 0.
    ///
    /// @throws be.imgn.script.ScriptTrap `integer division by zero` if `divisor` is 0
    public static int remainder(int dividend, int divisor) {
        if (divisor == 0) {
            throw Traps.integerDivisionByZero();
        }
        return dividend % divisor;
    }
}
