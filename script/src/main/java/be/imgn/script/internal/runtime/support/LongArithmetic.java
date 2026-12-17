package be.imgn.script.internal.runtime.support;

/// The `i64` operations that can trap (`docs/language/06-expressions.md` 6.2, 6.8): unlike `i32` arithmetic, which
/// wraps, `i64` arithmetic traps with `integer overflow` when the exact result does not fit in 64 bits. Generated
/// code calls these for every `+ - * / %`, unary `-` and checked conversion of an `i64`; the JIT inlines them, and
/// none allocates. The compiler's constant folding decides with the same predicates
/// ([#additionOverflows(long, long, long)] and the others), so it gives the same results.
public final class LongArithmetic {

    /// `2^63` as a `float`, exactly: the first `f32` above every `i64`.
    private static final float TWO_TO_THE_63 = 0x1p63f;

    private LongArithmetic() {}

    /// Returns `left + right`.
    ///
    /// @throws be.imgn.script.ScriptTrap `integer overflow` if the sum does not fit
    public static long add(long left, long right) {
        var sum = left + right;
        if (additionOverflows(left, right, sum)) {
            throw Traps.integerOverflow();
        }
        return sum;
    }

    /// Returns `left - right`.
    ///
    /// @throws be.imgn.script.ScriptTrap `integer overflow` if the difference does not fit
    public static long subtract(long left, long right) {
        var difference = left - right;
        if (subtractionOverflows(left, right, difference)) {
            throw Traps.integerOverflow();
        }
        return difference;
    }

    /// Returns `left * right`.
    ///
    /// @throws be.imgn.script.ScriptTrap `integer overflow` if the product does not fit
    public static long multiply(long left, long right) {
        var high = Math.multiplyHigh(left, right);
        var low = left * right;
        if (multiplicationOverflows(high, low)) {
            throw Traps.integerOverflow();
        }
        return low;
    }

    /// Returns `-operand`.
    ///
    /// @throws be.imgn.script.ScriptTrap `integer overflow` for `i64.min`
    public static long negate(long operand) {
        if (operand == Long.MIN_VALUE) {
            throw Traps.integerOverflow();
        }
        return -operand;
    }

    /// Divides, truncating toward zero.
    ///
    /// @throws be.imgn.script.ScriptTrap `integer division by zero` if `divisor` is 0, `integer overflow` for
    ///     `i64.min / -1`
    public static long divide(long dividend, long divisor) {
        if (divisor == 0) {
            throw Traps.integerDivisionByZero();
        }
        if (dividend == Long.MIN_VALUE && divisor == -1) {
            throw Traps.integerOverflow();
        }
        return dividend / divisor;
    }

    /// Returns the remainder, with the sign of the dividend, as Java's `%` does: `i64.min % -1` is 0.
    ///
    /// @throws be.imgn.script.ScriptTrap `integer division by zero` if `divisor` is 0
    public static long remainder(long dividend, long divisor) {
        if (divisor == 0) {
            throw Traps.integerDivisionByZero();
        }
        return dividend % divisor;
    }

    /// Implements `i32(x)` of an `i64`: the same value.
    ///
    /// @throws be.imgn.script.ScriptTrap `conversion out of range` unless it fits in an `i32`
    public static int toI32(long value) {
        if (!fitsI32(value)) {
            throw Traps.conversionOutOfRange();
        }
        return (int) value;
    }

    /// Implements `i64(x)` of an `f32`: truncates toward zero.
    ///
    /// @throws be.imgn.script.ScriptTrap `conversion out of range` for NaN, an infinity, or a value whose
    ///     truncation does not fit in an `i64`
    public static long fromF32(float value) {
        if (!fitsI64(value)) {
            throw Traps.conversionOutOfRange();
        }
        return (long) value;
    }

    /// Returns whether `left + right`, whose wrapped value is `sum`, overflowed: both operands have a sign the sum
    /// does not have.
    public static boolean additionOverflows(long left, long right, long sum) {
        return ((left ^ sum) & (right ^ sum)) < 0;
    }

    /// Returns whether `left - right`, whose wrapped value is `difference`, overflowed: the operands' signs differ,
    /// and the difference has the sign of `right`.
    public static boolean subtractionOverflows(long left, long right, long difference) {
        return ((left ^ right) & (left ^ difference)) < 0;
    }

    /// Returns whether a product whose 128-bit value has the high half `high` and the low half `low` does not fit
    /// in 64 bits: the high half is not the sign extension of the low half.
    public static boolean multiplicationOverflows(long high, long low) {
        return high != (low >> (Long.SIZE - 1));
    }

    /// Returns whether `value` fits in an `i32`.
    public static boolean fitsI32(long value) {
        return value == (int) value;
    }

    /// Returns whether `value` truncates to an `i64`: it is neither NaN nor infinite, and lies in
    /// `-2^63 <= value < 2^63` (every `f32` in that range has an integral part that fits).
    public static boolean fitsI64(float value) {
        return value >= -TWO_TO_THE_63 && value < TWO_TO_THE_63;
    }
}
