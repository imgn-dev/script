package be.imgn.script.internal.runtime.support;

/// The VM's random generator (milestone 2 design 8): what the namespace `random` and the host's `VmRandom` draw from.
///
/// It is PCG32 (PCG-XSH-RR with a 64-bit state, on PCG's default stream), implemented here rather than taken from
/// `java.util.Random` or `java.util.random`, whose bounded methods are not specified to stay the same across Java
/// releases and whose state cannot be saved. The sequence of results is a function of the seed and of the calls
/// alone, on every machine and every Java release: each method consumes a number of outputs that depends only on
/// those outputs and its arguments.
///
/// Each VM has one; it is the linkage entry of every unit that uses `random`. The methods trap with `invalid
/// argument` on arguments outside their domain; the host's `VmRandom` checks its arguments first.
public final class DeterministicRandom {

    /// The multiplier of PCG's 64-bit linear congruential step.
    private static final long MULTIPLIER = 6364136223846793005L;

    /// The increment of the linear congruential step: PCG's default stream, odd as the step requires.
    private static final long INCREMENT = 1442695040888963407L;

    /// The shift that folds the high bits of the old state into the bits the output keeps (PCG's "xorshift").
    private static final int OUTPUT_XORSHIFT = 18;

    /// The shift that keeps 32 bits of the xorshifted state, starting at bit 27, as the output before its rotation.
    private static final int OUTPUT_SHIFT = 27;

    /// The shift that keeps the top 5 bits of the old state, which give the rotation of the output (0 to 31).
    private static final int ROTATION_SHIFT = 59;

    /// The low bits of an output that `nextF32` drops, keeping 24, the precision of an `f32`.
    private static final int F32_DROPPED_BITS = 8;

    /// 2⁻²⁴: the 24 bits `nextF32` keeps, scaled by it, give a multiple of 2⁻²⁴ in `[0, 1)`, exactly.
    private static final float F32_UNIT = 0x1p-24f;

    /// The low 32 bits of a `long`.
    private static final long LOW_HALF = 0xFFFF_FFFFL;

    /// 2³², the number of `i32` values.
    private static final long I32_VALUE_COUNT = 0x1_0000_0000L;

    private long state;

    /// Creates a generator seeded with `seed`, as [#seed(long)] does.
    public DeterministicRandom(long seed) {
        seed(seed);
    }

    /// Restarts the sequence from `seed`, as PCG's reference `pcg32_srandom_r` does on the default stream: from a
    /// zero state, one step, `seed` added, one more step.
    public void seed(long seed) {
        state = 0;
        next();
        state += seed;
        next();
    }

    /// Returns the generator's state, from which [#restoreState(long)] continues the same sequence (milestone 7
    /// design 4.9). For the runtime.
    public long state() {
        return state;
    }

    /// Sets the generator's state to `savedState`, one [#state()] returned, so that the sequence continues as
    /// it would have from there. Every `long` is a valid state. For the runtime.
    public void restoreState(long savedState) {
        state = savedState;
    }

    /// Implements `random.nextI32(bound)`: uniform in `0..bound` (exclusive). Traps with `invalid argument` if
    /// `bound <= 0`.
    public int nextI32(int bound) {
        if (bound <= 0) {
            throw Traps.invalidArgument();
        }
        return bounded(bound);
    }

    /// Implements `random.nextF32()`: uniform in `[0, 1)`, a multiple of 2⁻²⁴, from the top 24 bits of one output.
    public float nextF32() {
        return (next() >>> F32_DROPPED_BITS) * F32_UNIT;
    }

    /// Implements the `i32` form of `random.range(min, max)`: uniform in `min..=max` (inclusive). Traps with
    /// `invalid argument` if `min > max`. The full range of `i32` is one output as it is.
    public int rangeI32(int min, int max) {
        if (min > max) {
            throw Traps.invalidArgument();
        }
        var valueCount = (long) max - min + 1;
        if (valueCount == I32_VALUE_COUNT) {
            return next();
        }
        // The offset is below 2³², so adding it with `int` arithmetic, which wraps, lands in `min..=max`.
        return min + bounded(valueCount);
    }

    /// Implements `random.nextI64(bound)`: uniform in `0..bound` (exclusive), from two outputs per attempt. Traps
    /// with `invalid argument` if `bound <= 0`.
    public long nextI64(long bound) {
        if (bound <= 0) {
            throw Traps.invalidArgument();
        }
        return bounded64(bound);
    }

    /// Implements the `i64` form of `random.range(min, max)`: uniform in `min..=max` (inclusive), from two outputs
    /// per attempt. Traps with `invalid argument` if `min > max`. The full range of `i64` is two outputs as they
    /// are.
    public long rangeI64(long min, long max) {
        if (min > max) {
            throw Traps.invalidArgument();
        }
        // The number of values, unsigned: 0 when the range covers all 2⁶⁴ of them.
        var valueCount = max - min + 1;
        if (valueCount == 0) {
            return next64();
        }
        // The offset is below 2⁶⁴, so adding it with `long` arithmetic, which wraps, lands in `min..=max`.
        return min + bounded64(valueCount);
    }

    /// Implements the `f32` form of `random.range(min, max)`: `min + (max - min) * nextF32()` in `f32` arithmetic,
    /// which rounding can lift above `max`, so at most `max`. Traps with `invalid argument` unless `min <= max` and
    /// `max - min` is finite.
    public float rangeF32(float min, float max) {
        if (!isValidF32Range(min, max)) {
            throw Traps.invalidArgument();
        }
        var value = min + (max - min) * nextF32();
        return Math.min(value, max);
    }

    /// Returns whether `min..=max` is a range `rangeF32` accepts; a NaN makes `min <= max` false.
    private static boolean isValidF32Range(float min, float max) {
        return min <= max && Float.isFinite(max - min);
    }

    /// Returns a value uniform in `0..bound` (exclusive), as an unsigned `int`, for `bound` in `1..2³²−1`, with
    /// Lemire's method: the high half of an output times `bound` is uniform once the products whose low half falls
    /// below `(2³² − bound) mod bound` are drawn again. That threshold is computed, with a division, only when the
    /// low half is below `bound`, which is rare for small bounds.
    private int bounded(long bound) {
        var product = nextTimes(bound);
        if ((product & LOW_HALF) < bound) {
            var threshold = (I32_VALUE_COUNT - bound) % bound;
            while ((product & LOW_HALF) < threshold) {
                product = nextTimes(bound);
            }
        }
        return (int) (product >>> Integer.SIZE);
    }

    /// Returns the next output, unsigned, times `bound`: a 64-bit product, which can exceed `Long.MAX_VALUE` and is
    /// then read as unsigned.
    private long nextTimes(long bound) {
        return Integer.toUnsignedLong(next()) * bound;
    }

    /// Returns a value uniform in `0..bound` (exclusive), as an unsigned `long`, for an unsigned `bound` in
    /// `1..2⁶⁴−1`, with Lemire's method on 128-bit products, as [#bounded(long)] does on 64-bit ones: the high half
    /// of [#next64()] times `bound` is uniform once the products whose low half falls below `(2⁶⁴ − bound) mod
    /// bound` are drawn again.
    private long bounded64(long bound) {
        var value = next64();
        var low = value * bound;
        if (Long.compareUnsigned(low, bound) < 0) {
            var threshold = Long.remainderUnsigned(-bound, bound);
            while (Long.compareUnsigned(low, threshold) < 0) {
                value = next64();
                low = value * bound;
            }
        }
        return Math.unsignedMultiplyHigh(value, bound);
    }

    /// Returns 64 bits from two outputs: the first gives the high half, the second the low half.
    private long next64() {
        var high = (long) next() << Integer.SIZE;
        return high | Integer.toUnsignedLong(next());
    }

    /// Advances the state by one linear congruential step and returns the output of the old state (PCG's
    /// `pcg32_random_r`): its high bits, xorshifted and truncated to 32, then rotated right by its top 5 bits.
    private int next() {
        var oldState = state;
        state = oldState * MULTIPLIER + INCREMENT;
        var xorShifted = (int) (((oldState >>> OUTPUT_XORSHIFT) ^ oldState) >>> OUTPUT_SHIFT);
        var rotation = (int) (oldState >>> ROTATION_SHIFT);
        return Integer.rotateRight(xorShifted, rotation);
    }
}
