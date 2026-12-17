package be.imgn.script.internal.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import be.imgn.script.ScriptTrap;
import be.imgn.script.TrapKind;
import be.imgn.script.internal.runtime.support.DeterministicMath;
import be.imgn.script.internal.runtime.support.LongArithmetic;
import be.imgn.script.internal.runtime.support.Numbers;
import be.imgn.script.internal.runtime.support.ReturnRegisters;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import java.util.function.LongSupplier;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/// The `i64` operations (`docs/language/06-expressions.md` 6.2, 6.8, `14-standard-library.md` 14.3, 14.5): each
/// against the exact result in `BigInteger`, on the edges of the range and on random operands, trapping exactly when
/// the exact result does not fit.
class LongMathTest {

    private static final BigInteger MIN = BigInteger.valueOf(Long.MIN_VALUE);
    private static final BigInteger MAX = BigInteger.valueOf(Long.MAX_VALUE);

    private static final int RANDOM_CASES = 20_000;

    private static final long SEED = 0x1_64L;

    /// The operands every operation is tried on, each with every other: the bounds, their neighbours, zero, the
    /// units, the bounds of `i32` and of 2^32, and a few in between.
    private static final long[] EDGES = {
        Long.MIN_VALUE,
        Long.MIN_VALUE + 1,
        Long.MIN_VALUE / 2,
        -3_037_000_500L,
        -4_294_967_296L,
        Integer.MIN_VALUE,
        -3,
        -2,
        -1,
        0,
        1,
        2,
        3,
        7,
        Integer.MAX_VALUE,
        4_294_967_296L,
        3_037_000_499L,
        3_037_000_500L,
        Long.MAX_VALUE / 2,
        Long.MAX_VALUE - 1,
        Long.MAX_VALUE,
    };

    @Test
    void arithmeticIsExactOrTraps() {
        for (var left : operands()) {
            for (var right : EDGES) {
                checkArithmetic(left, right);
                checkArithmetic(right, left);
            }
        }
        var random = new SplittableRandom(SEED);
        for (var index = 0; index < RANDOM_CASES; index++) {
            checkArithmetic(random.nextLong(), random.nextLong() >> random.nextInt(64));
        }
    }

    @Test
    void negationTrapsOnlyOnTheMinimum() {
        for (var value : operands()) {
            expect(BigInteger.valueOf(value).negate(), () -> LongArithmetic.negate(value), TrapKind.INTEGER_OVERFLOW);
            expect(BigInteger.valueOf(value).abs(), () -> DeterministicMath.abs(value), TrapKind.INTEGER_OVERFLOW);
        }
    }

    @Test
    void conversionsToI32TrapOutsideItsRange() {
        for (var value : operands()) {
            var exact = BigInteger.valueOf(value);
            var fits = value >= Integer.MIN_VALUE && value <= Integer.MAX_VALUE;
            expect(fits ? exact : null, () -> LongArithmetic.toI32(value), TrapKind.CONVERSION_OUT_OF_RANGE);
        }
    }

    /// `i64(x)` truncates an `f32` toward zero; NaN, the infinities and the floats of 2^63 or more in magnitude,
    /// but `-2^63` itself, trap.
    @Test
    void conversionsFromF32TruncateOrTrap() {
        var floats = new ArrayList<Float>(List.of(
                0f,
                -0f,
                0.99f,
                -0.99f,
                2.5f,
                -2.5f,
                1e18f,
                -0x1p63f,
                0x1p63f,
                Math.nextDown(0x1p63f),
                Math.nextUp(-0x1p63f),
                Math.nextDown(-0x1p63f),
                Float.MAX_VALUE,
                -Float.MAX_VALUE,
                Float.MIN_VALUE,
                Float.NaN,
                Float.POSITIVE_INFINITY,
                Float.NEGATIVE_INFINITY));
        var random = new SplittableRandom(SEED);
        for (var index = 0; index < RANDOM_CASES; index++) {
            floats.add(Float.intBitsToFloat(random.nextInt()));
        }
        for (float value : floats) {
            @Nullable BigInteger exact = null;
            if (Float.isFinite(value)) {
                var truncated =
                        new BigDecimal(value).setScale(0, RoundingMode.DOWN).toBigInteger();
                exact = fits(truncated) ? truncated : null;
            }
            expect(exact, () -> LongArithmetic.fromF32(value), TrapKind.CONVERSION_OUT_OF_RANGE);
        }
    }

    @Test
    void mulDivIsTheExactQuotientRoundedAsNamed() {
        for (var a : operands()) {
            for (var b : EDGES) {
                for (var c : EDGES) {
                    checkMulDiv(a, b, c);
                }
            }
        }
        var random = new SplittableRandom(SEED);
        for (var index = 0; index < RANDOM_CASES; index++) {
            checkMulDiv(random.nextLong(), random.nextLong(), random.nextLong() >> random.nextInt(64));
        }
    }

    /// `math.pow` on `i64` is the exact power, by repeated squaring: it traps when the power does not fit, and on a
    /// negative exponent, even when the base is 1.
    @Test
    void powIsExactOrTraps() {
        var bases = new long[] {Long.MIN_VALUE, -3, -2, -1, 0, 1, 2, 3, 10, 3_037_000_499L, Long.MAX_VALUE};
        for (var base : bases) {
            for (var exponent = -2; exponent <= 70; exponent++) {
                var power = exponent;
                var exact = exponent < 0 ? null : BigInteger.valueOf(base).pow(exponent);
                var kind = exponent < 0 ? TrapKind.INVALID_ARGUMENT : TrapKind.INTEGER_OVERFLOW;
                expect(exact, () -> DeterministicMath.pow(base, power), kind);
            }
            var large = base >= -1 && base <= 1 ? BigInteger.valueOf(base) : null;
            expect(large, () -> DeterministicMath.pow(base, Integer.MAX_VALUE), TrapKind.INTEGER_OVERFLOW);
        }
    }

    /// `i64.parse` accepts exactly what `Long.parseLong` accepts without a `+`: an optional `-` and ASCII digits.
    @Test
    void parseI64AcceptsTheDecimalsOfTheRange() {
        var registers = new ReturnRegisters();
        var texts = new ArrayList<String>(List.of(
                "0",
                "-0",
                "00000000000000000000000000001",
                "9223372036854775807",
                "-9223372036854775808",
                "9223372036854775808",
                "-9223372036854775809",
                "18446744073709551616",
                "",
                "-",
                "+1",
                "1-",
                "1 ",
                "0x1",
                "١"));
        var random = new SplittableRandom(SEED);
        for (var index = 0; index < RANDOM_CASES; index++) {
            texts.add(Long.toString(random.nextLong() >> random.nextInt(64)));
        }
        for (var text : texts) {
            var tag = Numbers.parseI64(registers, text);
            var valid = text.matches("-?[0-9]+") && fits(new BigInteger(text));
            assertThat(tag).as(text).isEqualTo(valid ? 0 : 1);
            assertThat(registers.getLong(0)).as(text).isEqualTo(valid ? Long.parseLong(text) : 0);
        }
    }

    private static List<Long> operands() {
        var operands = new ArrayList<Long>();
        for (var edge : EDGES) {
            operands.add(edge);
        }
        return operands;
    }

    private static void checkArithmetic(long left, long right) {
        var exactLeft = BigInteger.valueOf(left);
        var exactRight = BigInteger.valueOf(right);
        expect(exactLeft.add(exactRight), () -> LongArithmetic.add(left, right), TrapKind.INTEGER_OVERFLOW);
        expect(exactLeft.subtract(exactRight), () -> LongArithmetic.subtract(left, right), TrapKind.INTEGER_OVERFLOW);
        expect(exactLeft.multiply(exactRight), () -> LongArithmetic.multiply(left, right), TrapKind.INTEGER_OVERFLOW);
        if (right == 0) {
            expect(null, () -> LongArithmetic.divide(left, right), TrapKind.INTEGER_DIVISION_BY_ZERO);
            expect(null, () -> LongArithmetic.remainder(left, right), TrapKind.INTEGER_DIVISION_BY_ZERO);
        } else {
            // BigInteger divides and takes the remainder as Java does: truncated, the remainder of the dividend's
            // sign.
            expect(exactLeft.divide(exactRight), () -> LongArithmetic.divide(left, right), TrapKind.INTEGER_OVERFLOW);
            expect(exactLeft.remainder(exactRight), () -> LongArithmetic.remainder(left, right), null);
        }
    }

    private static void checkMulDiv(long a, long b, long c) {
        var kind = c == 0 ? TrapKind.INTEGER_DIVISION_BY_ZERO : TrapKind.INTEGER_OVERFLOW;
        expect(quotient(a, b, c, RoundingMode.DOWN), () -> DeterministicMath.mulDiv(a, b, c), kind);
        expect(quotient(a, b, c, RoundingMode.CEILING), () -> DeterministicMath.mulDivCeil(a, b, c), kind);
        expect(halfUpQuotient(a, b, c), () -> DeterministicMath.mulDivRound(a, b, c), kind);
    }

    /// Returns `a * b / c` rounded by `mode`, or `null` if `c` is 0 or the result does not fit.
    private static @Nullable BigInteger quotient(long a, long b, long c, RoundingMode mode) {
        if (c == 0) {
            return null;
        }
        var product = new BigDecimal(BigInteger.valueOf(a).multiply(BigInteger.valueOf(b)));
        var result = product.divide(new BigDecimal(c), 0, mode).toBigIntegerExact();
        return fits(result) ? result : null;
    }

    /// Returns `a * b / c` rounded to the nearest, a half toward positive infinity: the floor of the quotient plus
    /// one half, or `null` if `c` is 0 or the result does not fit.
    private static @Nullable BigInteger halfUpQuotient(long a, long b, long c) {
        if (c == 0) {
            return null;
        }
        var product = BigInteger.valueOf(a).multiply(BigInteger.valueOf(b));
        var divisor = BigInteger.valueOf(c);
        if (c < 0) {
            product = product.negate();
            divisor = divisor.negate();
        }
        // floor(p / d + 1/2) = floor((2p + d) / 2d) for a positive d.
        var numerator = new BigDecimal(product.shiftLeft(1).add(divisor));
        var result = numerator
                .divide(new BigDecimal(divisor.shiftLeft(1)), 0, RoundingMode.FLOOR)
                .toBigIntegerExact();
        return fits(result) ? result : null;
    }

    private static boolean fits(BigInteger value) {
        return value.compareTo(MIN) >= 0 && value.compareTo(MAX) <= 0;
    }

    /// Checks that `call` returns `exact`, or, when `exact` is `null` or does not fit, traps with `kind`.
    private static void expect(@Nullable BigInteger exact, LongSupplier call, @Nullable TrapKind kind) {
        if (exact != null && fits(exact)) {
            assertThat(BigInteger.valueOf(call.getAsLong())).isEqualTo(exact);
        } else {
            var trap = catchThrowableOfType(ScriptTrap.class, call::getAsLong);
            assertThat(trap).as("expected a trap instead of a result").isNotNull();
            assertThat(trap.kind()).isEqualTo(kind);
        }
    }
}
