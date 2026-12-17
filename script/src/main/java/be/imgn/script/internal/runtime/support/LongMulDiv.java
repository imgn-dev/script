package be.imgn.script.internal.runtime.support;

/// `math.mulDiv`, `math.mulDivRound` and `math.mulDivCeil` (`docs/language/14-standard-library.md` 14.3): `a * b / c`
/// with the exact 128-bit product, without allocating.
///
/// The work is done on magnitudes: the product of `|a|` and `|b|` as an unsigned 128-bit number
/// ([Math#unsignedMultiplyHigh(long, long)] and the low half), divided by `|c|` as an unsigned 64-bit number with
/// the 128-by-64 division of Hacker's Delight (`divlu`, 2nd edition, 9-3), which gives the truncated quotient's
/// magnitude and the remainder; the sign and the rounding are applied last. `|i64.min|` is `2^63`, which an unsigned
/// `long` holds, so no input needs a special case.
final class LongMulDiv {

    /// Truncates toward zero.
    static final int TRUNCATE = 0;

    /// Rounds to the nearest integer, a half toward positive infinity.
    static final int ROUND_HALF_UP = 1;

    /// Rounds toward positive infinity.
    static final int CEIL = 2;

    /// The base of the 32-bit digits of the division.
    private static final long DIGIT_BASE = 1L << Integer.SIZE;

    private static final long DIGIT_MASK = DIGIT_BASE - 1;

    private LongMulDiv() {}

    /// Returns `a * b / c` rounded as `rounding` says.
    ///
    /// @throws be.imgn.script.ScriptTrap `integer division by zero` if `c` is 0, `integer overflow` if the result
    ///     does not fit in an `i64`
    static long of(long a, long b, long c, int rounding) {
        if (c == 0) {
            throw Traps.integerDivisionByZero();
        }
        var negative = ((a < 0) ^ (b < 0) ^ (c < 0)) && a != 0 && b != 0;
        var left = Math.abs(a);
        var right = Math.abs(b);
        var divisor = Math.abs(c);
        var high = Math.unsignedMultiplyHigh(left, right);
        var low = left * right;
        if (Long.compareUnsigned(high, divisor) >= 0) {
            // The quotient needs more than 64 bits.
            throw Traps.integerOverflow();
        }
        var quotient = divideUnsigned(high, low, divisor);
        var remainder = low - quotient * divisor;
        var roundsUp = switch (rounding) {
            case ROUND_HALF_UP -> {
                // remainder < divisor <= 2^63, so twice the remainder fits in an unsigned long.
                var order = Long.compareUnsigned(remainder << 1, divisor);
                yield negative ? order > 0 : order >= 0;
            }
            case CEIL -> !negative && remainder != 0;
            default -> false;
        };
        if (roundsUp) {
            if (quotient == -1L) {
                throw Traps.integerOverflow();
            }
            quotient++;
        }
        return signed(quotient, negative);
    }

    /// Returns the magnitude `magnitude`, an unsigned `long`, with its sign.
    ///
    /// @throws be.imgn.script.ScriptTrap `integer overflow` if the signed value does not fit in an `i64`
    private static long signed(long magnitude, boolean negative) {
        if (negative) {
            if (Long.compareUnsigned(magnitude, Long.MIN_VALUE) > 0) {
                throw Traps.integerOverflow();
            }
            return -magnitude;
        }
        if (magnitude < 0) {
            throw Traps.integerOverflow();
        }
        return magnitude;
    }

    /// Returns the quotient of the unsigned 128-bit number `high:low` by the unsigned `divisor`, which must be
    /// above `high` (unsigned), so that the quotient fits in 64 bits.
    static long divideUnsigned(long high, long low, long divisor) {
        var shift = Long.numberOfLeadingZeros(divisor);
        var normalised = divisor << shift;
        var divisorHigh = normalised >>> Integer.SIZE;
        var divisorLow = normalised & DIGIT_MASK;
        var top = shift == 0 ? high : (high << shift) | (low >>> (Long.SIZE - shift));
        var shiftedLow = low << shift;
        var digit1 = shiftedLow >>> Integer.SIZE;
        var digit0 = shiftedLow & DIGIT_MASK;

        var quotientHigh = Long.divideUnsigned(top, divisorHigh);
        var rest = top - quotientHigh * divisorHigh;
        while (Long.compareUnsigned(quotientHigh, DIGIT_BASE) >= 0
                || Long.compareUnsigned(quotientHigh * divisorLow, DIGIT_BASE * rest + digit1) > 0) {
            quotientHigh--;
            rest += divisorHigh;
            if (Long.compareUnsigned(rest, DIGIT_BASE) >= 0) {
                break;
            }
        }
        // Exact modulo 2^64: the true value is below the divisor.
        var middle = top * DIGIT_BASE + digit1 - quotientHigh * normalised;

        var quotientLow = Long.divideUnsigned(middle, divisorHigh);
        rest = middle - quotientLow * divisorHigh;
        while (Long.compareUnsigned(quotientLow, DIGIT_BASE) >= 0
                || Long.compareUnsigned(quotientLow * divisorLow, DIGIT_BASE * rest + digit0) > 0) {
            quotientLow--;
            rest += divisorHigh;
            if (Long.compareUnsigned(rest, DIGIT_BASE) >= 0) {
                break;
            }
        }
        return quotientHigh * DIGIT_BASE + quotientLow;
    }
}
