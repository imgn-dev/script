package be.imgn.script.internal.runtime.support;

/// The arithmetic of a clock in whole ticks ([be.imgn.script.Engine.Builder#ticksPerSecond(int)]): every result is
/// exact, computed in integers from the bits of an `f32`, so that a wait lasts the same number of ticks on every
/// machine and at every tick.
///
/// No static initialiser, no lambda, no string concatenation, as everywhere in this package.
public final class TickClock {

    /// The tick deadline that is never reached: that of an infinite wait, and of a wait too long for a `long`.
    public static final long NEVER = Long.MAX_VALUE;

    private static final int FLOAT_FRACTION_BITS = 23;
    private static final int FLOAT_EXPONENT_MASK = 0xFF;
    private static final int FLOAT_FRACTION_MASK = 0x7F_FFFF;
    private static final int FLOAT_IMPLICIT_BIT = 0x80_0000;

    /// The exponent of the last bit of a float's significand: a float is `significand × 2^(exponent - 150)`, and a
    /// subnormal one `fraction × 2^-149`.
    private static final int FLOAT_EXPONENT_BIAS = 150;

    private static final int SUBNORMAL_EXPONENT = -149;

    /// Beyond this shift a product of a significand and a tick rate, below 2^55, is less than a half.
    private static final int SHIFT_BELOW_HALF = 56;

    private TickClock() {}

    /// Returns the number of ticks a wait of `seconds` lasts on a clock of `ticksPerSecond` ticks per second: the
    /// whole number nearest to `seconds × ticksPerSecond`, computed exactly from the value of `seconds`, a half
    /// rounded up, and at least 1; 0 for `0.0`, a negative value and NaN, which wait for the next tick;
    /// [#NEVER] for `+∞` and for a count beyond a `long`.
    public static long ticksOf(float seconds, int ticksPerSecond) {
        if (!(seconds > 0)) {
            return 0;
        }
        if (seconds == Float.POSITIVE_INFINITY) {
            return NEVER;
        }
        var bits = Float.floatToRawIntBits(seconds);
        var biased = (bits >>> FLOAT_FRACTION_BITS) & FLOAT_EXPONENT_MASK;
        var fraction = bits & FLOAT_FRACTION_MASK;
        long significand;
        int exponent;
        if (biased == 0) {
            significand = fraction;
            exponent = SUBNORMAL_EXPONENT;
        } else {
            significand = fraction | FLOAT_IMPLICIT_BIT;
            exponent = biased - FLOAT_EXPONENT_BIAS;
        }
        // Below 2^24 × 2^31 = 2^55: exact in a long.
        var product = significand * ticksPerSecond;
        long ticks;
        if (exponent >= 0) {
            ticks = exponent >= Long.numberOfLeadingZeros(product) ? NEVER : product << exponent;
        } else {
            var shift = -exponent;
            ticks = shift > SHIFT_BELOW_HALF ? 0 : (product + (1L << (shift - 1))) >>> shift;
        }
        return Math.max(1, ticks);
    }

    /// Returns the tick at which a wait of `ticks` ticks that begins at the tick `now` ends: `now + ticks`, or
    /// [#NEVER] if that is beyond a `long`, or if `ticks` is [#NEVER].
    public static long deadline(long now, long ticks) {
        return ticks >= NEVER - now ? NEVER : now + ticks;
    }
}
