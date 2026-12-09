package be.imgn.script.internal.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.internal.runtime.support.DeterministicMath;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

/// Pins the precision design 7 guarantees for each function of `math`, against [BigDecimalReference]: exact results
/// for the exact operations, correctly rounded `sqrt`, and faithfully rounded transcendental functions (one of the two
/// `float` values around the exact result, an infinity being the value around one beyond `f32.max`).
///
/// The arguments are edge values, powers of two, and a pseudo-random spread from a fixed seed, so every run, on every
/// machine, tests the same values.
class MathPrecisionTest {

    private static final long SEED = 0x5eed_2026L;

    private static final int RANDOM_SAMPLES = 1_500;

    private static final float[] EDGE_VALUES = {
        0f,
        -0f,
        1f,
        -1f,
        0.5f,
        -0.5f,
        2f,
        3f,
        10f,
        0.1f,
        Float.MIN_VALUE,
        -Float.MIN_VALUE,
        Float.MIN_NORMAL,
        Float.MAX_VALUE,
        -Float.MAX_VALUE,
        (float) Math.PI,
        (float) (Math.PI / 2),
        (float) (Math.PI / 4),
        1e-10f,
        1e10f,
        0x1p23f,
        0x1p23f + 0.5f,
        8388607.5f,
        0.49999997f,
        2.5f,
        -2.5f
    };

    private static final int MINIMUM_EXPONENT = -149;

    private static final int MAXIMUM_EXPONENT = 127;

    private static final MathContext SHOWN_DIGITS = new MathContext(20);

    @Test
    void exactOperationsAreExact() {
        for (var x : arguments(Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY)) {
            if (!Float.isFinite(x)) {
                continue;
            }
            var exact = BigDecimalReference.exact(x);
            assertExact("floor", x, DeterministicMath.floor(x), exact.setScale(0, RoundingMode.FLOOR));
            assertExact("ceil", x, DeterministicMath.ceil(x), exact.setScale(0, RoundingMode.CEILING));
            assertExact("trunc", x, DeterministicMath.trunc(x), exact.setScale(0, RoundingMode.DOWN));
            assertExact("round", x, DeterministicMath.round(x), exact.setScale(0, RoundingMode.HALF_UP));
            assertExact("abs", x, DeterministicMath.abs(x), exact.abs());
            assertExact("sign", x, DeterministicMath.sign(x), BigDecimal.valueOf(exact.signum()));
            // A zero result keeps the sign of the argument.
            if (DeterministicMath.round(x) == 0) {
                assertThat(Math.copySign(1f, DeterministicMath.round(x))).isEqualTo(Math.copySign(1f, x));
            }
        }
    }

    @Test
    void sqrtIsCorrectlyRounded() {
        for (var x : arguments(0, Float.MAX_VALUE)) {
            var exact = BigDecimalReference.sqrt(BigDecimalReference.exact(x));
            assertThat(DeterministicMath.sqrt(x)).as("sqrt(%s)", x).isEqualTo(exact.floatValue());
        }
    }

    @Test
    void expIsFaithfullyRounded() {
        checkUnary("exp", DeterministicMath::exp, BigDecimalReference::exp, -110, 90);
    }

    @Test
    void logIsFaithfullyRounded() {
        checkUnary("log", DeterministicMath::log, BigDecimalReference::log, Float.MIN_VALUE, Float.MAX_VALUE);
    }

    @Test
    void sinCosAndTanAreFaithfullyRoundedOverTheWholeRange() {
        checkUnary("sin", DeterministicMath::sin, BigDecimalReference::sin, -Float.MAX_VALUE, Float.MAX_VALUE);
        checkUnary("cos", DeterministicMath::cos, BigDecimalReference::cos, -Float.MAX_VALUE, Float.MAX_VALUE);
        checkUnary("tan", DeterministicMath::tan, BigDecimalReference::tan, -Float.MAX_VALUE, Float.MAX_VALUE);
    }

    @Test
    void inverseTrigonometricFunctionsAreFaithfullyRounded() {
        checkUnary("asin", DeterministicMath::asin, BigDecimalReference::asin, -1, 1);
        checkUnary("acos", DeterministicMath::acos, BigDecimalReference::acos, -1, 1);
        checkUnary("atan", DeterministicMath::atan, BigDecimalReference::atan, -Float.MAX_VALUE, Float.MAX_VALUE);
    }

    @Test
    void atan2IsFaithfullyRounded() {
        var ys = arguments(-Float.MAX_VALUE, Float.MAX_VALUE);
        var xs = arguments(-Float.MAX_VALUE, Float.MAX_VALUE).reversed();
        for (var index = 0; index < ys.size(); index++) {
            var y = ys.get(index);
            var x = xs.get(index);
            if (y == 0 && x == 0) {
                continue;
            }
            var exact = BigDecimalReference.atan2(BigDecimalReference.exact(y), BigDecimalReference.exact(x));
            if (y == 0 && x < 0) {
                // The sign of a zero `y` picks π or -π.
                exact = Math.copySign(1f, y) > 0 ? BigDecimalReference.PI : BigDecimalReference.PI.negate();
            }
            assertFaithful("atan2(" + y + ", " + x + ")", DeterministicMath.atan2(y, x), exact);
        }
    }

    @Test
    void powIsFaithfullyRounded() {
        var bases = arguments(Float.MIN_VALUE, 1e4f);
        var exponents = arguments(-30, 30);
        for (var index = 0; index < bases.size(); index++) {
            var x = bases.get(index);
            var y = exponents.get(index % exponents.size());
            var exact = BigDecimalReference.pow(BigDecimalReference.exact(x), BigDecimalReference.exact(y));
            assertFaithful("pow(" + x + ", " + y + ")", DeterministicMath.pow(x, y), exact);
        }
    }

    @Test
    void hypotIsFaithfullyRoundedAndDoesNotOverflowInBetween() {
        var xs = arguments(-Float.MAX_VALUE, Float.MAX_VALUE);
        var ys = arguments(-Float.MAX_VALUE, Float.MAX_VALUE).reversed();
        for (var index = 0; index < xs.size(); index++) {
            var x = xs.get(index);
            var y = ys.get(index);
            var exact = BigDecimalReference.hypot(BigDecimalReference.exact(x), BigDecimalReference.exact(y));
            assertFaithful("hypot(" + x + ", " + y + ")", DeterministicMath.hypot(x, y), exact);
        }
        assertThat(DeterministicMath.hypot(3e38f, 3e38f)).isInfinite();
    }

    @Test
    void resultsOutsideTheDomainOrRangeAreTheIeeeValues() {
        assertThat(DeterministicMath.exp(89f)).isInfinite();
        assertThat(DeterministicMath.exp(-110f)).isZero();
        assertThat(DeterministicMath.log(0f)).isEqualTo(Float.NEGATIVE_INFINITY);
        assertThat(DeterministicMath.log(-1f)).isNaN();
        assertThat(DeterministicMath.sqrt(-1f)).isNaN();
        assertThat(DeterministicMath.asin(1.5f)).isNaN();
        assertThat(DeterministicMath.acos(-1.5f)).isNaN();
        assertThat(DeterministicMath.pow(-8f, 1f / 3)).isNaN();
        assertThat(DeterministicMath.pow(-2f, 3f)).isEqualTo(-8f);
        assertThat(DeterministicMath.pow(10f, 39f)).isInfinite();
        assertThat(DeterministicMath.round(Float.NaN)).isNaN();
        assertThat(DeterministicMath.round(Float.NEGATIVE_INFINITY)).isEqualTo(Float.NEGATIVE_INFINITY);
    }

    @Test
    void aResultTwoUnitsInTheLastPlaceOffIsNotFaithful() {
        var exact = BigDecimalReference.exp(BigDecimal.ONE);
        var nearest = exact.floatValue();

        assertFaithful("e", nearest, exact);
        assertThatThrownBy(() -> assertFaithful("e", Math.nextUp(Math.nextUp(nearest)), exact))
                .isInstanceOf(AssertionError.class);
        assertThatThrownBy(() -> assertFaithful("e", Math.nextDown(Math.nextDown(nearest)), exact))
                .isInstanceOf(AssertionError.class);
    }

    private static void checkUnary(
            String name,
            FloatUnaryOperator function,
            Function<BigDecimal, BigDecimal> reference,
            float lowest,
            float highest) {
        for (var x : arguments(lowest, highest)) {
            assertFaithful(name + "(" + x + ")", function.apply(x), reference.apply(BigDecimalReference.exact(x)));
        }
    }

    /// Edge values, powers of two, pseudo-random `float` values uniform over their bit patterns (so over every
    /// magnitude), and pseudo-random values uniform over [`lowest`, `highest`], keeping those within that range.
    private static List<Float> arguments(float lowest, float highest) {
        var arguments = new ArrayList<Float>();
        for (var edge : EDGE_VALUES) {
            arguments.add(edge);
        }
        for (var exponent = MINIMUM_EXPONENT; exponent <= MAXIMUM_EXPONENT; exponent++) {
            arguments.add(Math.scalb(1f, exponent));
            arguments.add(-Math.scalb(1f, exponent));
        }
        var random = new SplittableRandom(SEED);
        for (var index = 0; index < RANDOM_SAMPLES; index++) {
            arguments.add(Float.intBitsToFloat(random.nextInt()));
            arguments.add((float) (lowest + ((double) highest - lowest) * random.nextDouble()));
        }
        var inRange = new ArrayList<Float>();
        for (var argument : arguments) {
            if (argument >= lowest && argument <= highest) {
                inRange.add(argument);
            }
        }
        return inRange;
    }

    private static void assertExact(String name, float argument, float result, BigDecimal exact) {
        assertThat(BigDecimalReference.exact(result).compareTo(exact))
                .as("%s(%s) = %s, exactly %s", name, argument, result, exact)
                .isZero();
    }

    /// Asserts that `result` is one of the two `float` values around `exact`, or `exact` itself if it is a `float`:
    /// below `-f32.max` or above `f32.max`, the value around it is an infinity.
    private static void assertFaithful(String call, float result, BigDecimal exact) {
        var nearest = exact.floatValue();
        float below;
        float above;
        if (Float.isInfinite(nearest) || BigDecimalReference.exact(nearest).compareTo(exact) <= 0) {
            below = nearest;
            above = Float.isInfinite(nearest) ? nearest : Math.nextUp(nearest);
        } else {
            below = Math.nextDown(nearest);
            above = nearest;
        }
        if (Float.isInfinite(below)) {
            below = above;
        }
        assertThat(result == below || result == above)
                .as("%s = %s, exactly %s, so %s or %s", call, result, exact.round(SHOWN_DIGITS), below, above)
                .isTrue();
    }

    /// A `float -> float` function of [DeterministicMath].
    @FunctionalInterface
    private interface FloatUnaryOperator {
        float apply(float x);
    }
}
