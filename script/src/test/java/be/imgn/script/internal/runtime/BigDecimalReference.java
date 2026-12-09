package be.imgn.script.internal.runtime;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.MathContext;
import java.math.RoundingMode;

/// High-precision reference values of the functions of `math` (design 7), to measure the error of the `float`
/// results: every result is computed with 60 significant digits, far more than the 9 that tell `float` values apart.
///
/// Arguments are reduced first (by powers of two for `exp` and `log`, modulo 2π for the trigonometric functions,
/// by halving the angle for `atan`) so that the series converge quickly; the other functions derive from these.
final class BigDecimalReference {

    /// π to 110 decimal places: enough to reduce any `float` argument (below 2¹²⁸) modulo 2π exactly to 60 digits.
    static final BigDecimal PI = new BigDecimal("3.14159265358979323846264338327950288419716939937510"
            + "58209749445923078164062862089986280348253421170679"
            + "8214808651");

    private static final MathContext PRECISION = new MathContext(60, RoundingMode.HALF_EVEN);

    /// Used where a large argument is reduced: its integer part has up to 39 digits, and 60 more must remain.
    private static final MathContext REDUCTION_PRECISION = new MathContext(150, RoundingMode.HALF_EVEN);

    private static final BigDecimal TWO = BigDecimal.valueOf(2);
    private static final BigDecimal TWO_PI = PI.multiply(TWO);
    private static final BigDecimal HALF_PI = PI.divide(TWO);

    /// Series stop once a term is below this, well beyond the working precision.
    private static final BigDecimal NEGLIGIBLE = BigDecimal.ONE.movePointLeft(70);

    /// `exp` and `atan` reduce their argument below this before summing their series.
    private static final BigDecimal SMALL = new BigDecimal("0.1");

    private static final double LOG2_OF_10 = Math.log(10) / Math.log(2);

    private static final BigDecimal LN2 =
            atanhSeries(BigDecimal.ONE.divide(BigDecimal.valueOf(3), PRECISION)).multiply(TWO, PRECISION);

    private BigDecimalReference() {}

    static BigDecimal exact(float x) {
        return new BigDecimal(x);
    }

    static BigDecimal sqrt(BigDecimal x) {
        return x.sqrt(PRECISION);
    }

    static BigDecimal exp(BigDecimal x) {
        var halvings = 0;
        var reduced = x;
        while (reduced.abs().compareTo(SMALL) > 0) {
            reduced = reduced.divide(TWO, PRECISION);
            halvings++;
        }
        var term = BigDecimal.ONE;
        var sum = BigDecimal.ONE;
        for (var n = 1; term.abs().compareTo(NEGLIGIBLE) > 0; n++) {
            term = term.multiply(reduced, PRECISION).divide(BigDecimal.valueOf(n), PRECISION);
            sum = sum.add(term, PRECISION);
        }
        // Each squaring doubles the relative error; the guard digits of the working precision absorb it.
        var squaringPrecision = new MathContext(PRECISION.getPrecision() + halvings, RoundingMode.HALF_EVEN);
        for (var i = 0; i < halvings; i++) {
            sum = sum.multiply(sum, squaringPrecision);
        }
        return sum.round(PRECISION);
    }

    /// The natural logarithm of a positive `x`: `x = m·2ᵉ` with `m` in [1, 2), then `log m` from the `atanh` series.
    static BigDecimal log(BigDecimal x) {
        var exponent = (long) Math.floor((x.precision() - x.scale() - 1) * LOG2_OF_10);
        var power = new BigDecimal(BigInteger.TWO.pow((int) Math.abs(exponent)));
        // Dividing by a power of two is exact in decimal.
        var mantissa = exponent >= 0 ? x.divide(power) : x.multiply(power);
        while (mantissa.compareTo(TWO) >= 0) {
            mantissa = mantissa.divide(TWO);
            exponent++;
        }
        while (mantissa.compareTo(BigDecimal.ONE) < 0) {
            mantissa = mantissa.multiply(TWO);
            exponent--;
        }
        var z = mantissa.subtract(BigDecimal.ONE).divide(mantissa.add(BigDecimal.ONE), PRECISION);
        var logMantissa = atanhSeries(z).multiply(TWO, PRECISION);
        return LN2.multiply(BigDecimal.valueOf(exponent), PRECISION).add(logMantissa, PRECISION);
    }

    static BigDecimal sin(BigDecimal x) {
        var r = reduceModuloTwoPi(x);
        var term = r;
        var sum = r;
        var square = r.multiply(r, PRECISION);
        for (var n = 1; term.abs().compareTo(NEGLIGIBLE) > 0; n++) {
            term = term.multiply(square, PRECISION).divide(BigDecimal.valueOf((2L * n) * (2L * n + 1)), PRECISION);
            sum = n % 2 == 1 ? sum.subtract(term, PRECISION) : sum.add(term, PRECISION);
        }
        return sum;
    }

    static BigDecimal cos(BigDecimal x) {
        var r = reduceModuloTwoPi(x);
        var term = BigDecimal.ONE;
        var sum = BigDecimal.ONE;
        var square = r.multiply(r, PRECISION);
        for (var n = 1; term.abs().compareTo(NEGLIGIBLE) > 0; n++) {
            term = term.multiply(square, PRECISION).divide(BigDecimal.valueOf((2L * n - 1) * (2L * n)), PRECISION);
            sum = n % 2 == 1 ? sum.subtract(term, PRECISION) : sum.add(term, PRECISION);
        }
        return sum;
    }

    static BigDecimal tan(BigDecimal x) {
        return sin(x).divide(cos(x), PRECISION);
    }

    static BigDecimal atan(BigDecimal x) {
        if (x.abs().compareTo(BigDecimal.ONE) > 0) {
            var inverse = atan(BigDecimal.ONE.divide(x, PRECISION));
            return x.signum() > 0
                    ? HALF_PI.subtract(inverse, PRECISION)
                    : HALF_PI.negate().subtract(inverse, PRECISION);
        }
        // atan(x) = 2·atan(x / (1 + sqrt(1 + x²))) halves the angle.
        var doublings = 0;
        var reduced = x;
        while (reduced.abs().compareTo(SMALL) > 0) {
            var root = BigDecimal.ONE.add(reduced.multiply(reduced, PRECISION)).sqrt(PRECISION);
            reduced = reduced.divide(BigDecimal.ONE.add(root), PRECISION);
            doublings++;
        }
        var term = reduced;
        var sum = reduced;
        var square = reduced.multiply(reduced, PRECISION);
        var power = reduced;
        for (var n = 1; term.abs().compareTo(NEGLIGIBLE) > 0; n++) {
            power = power.multiply(square, PRECISION);
            term = power.divide(BigDecimal.valueOf(2L * n + 1), PRECISION);
            sum = n % 2 == 1 ? sum.subtract(term, PRECISION) : sum.add(term, PRECISION);
        }
        return sum.multiply(TWO.pow(doublings), PRECISION);
    }

    /// The arc sine of `x` in [-1, 1].
    static BigDecimal asin(BigDecimal x) {
        var cosine = BigDecimal.ONE.subtract(x.multiply(x, PRECISION)).sqrt(PRECISION);
        if (cosine.signum() == 0) {
            return x.signum() > 0 ? HALF_PI : HALF_PI.negate();
        }
        return atan(x.divide(cosine, PRECISION));
    }

    static BigDecimal acos(BigDecimal x) {
        return HALF_PI.subtract(asin(x), PRECISION);
    }

    /// The angle of the point (`x`, `y`), not both zero, in (-π, π]; the sign of a zero `y` is the caller's concern.
    static BigDecimal atan2(BigDecimal y, BigDecimal x) {
        if (x.signum() == 0) {
            return y.signum() > 0 ? HALF_PI : HALF_PI.negate();
        }
        var angle = atan(y.divide(x, PRECISION));
        if (x.signum() > 0) {
            return angle;
        }
        return y.signum() >= 0 ? angle.add(PI, PRECISION) : angle.subtract(PI, PRECISION);
    }

    /// `x` raised to the power `y`, for a positive `x`.
    static BigDecimal pow(BigDecimal x, BigDecimal y) {
        return exp(y.multiply(log(x), PRECISION));
    }

    static BigDecimal hypot(BigDecimal x, BigDecimal y) {
        return x.multiply(x).add(y.multiply(y)).sqrt(PRECISION);
    }

    /// Returns `x - 2πk` in [-π, π].
    private static BigDecimal reduceModuloTwoPi(BigDecimal x) {
        var turns = x.divide(TWO_PI, REDUCTION_PRECISION).setScale(0, RoundingMode.HALF_EVEN);
        return x.subtract(TWO_PI.multiply(turns, REDUCTION_PRECISION), REDUCTION_PRECISION)
                .round(PRECISION);
    }

    /// `atanh(z) = z + z³/3 + z⁵/5 + ...` for a small `|z|`.
    private static BigDecimal atanhSeries(BigDecimal z) {
        var square = z.multiply(z, PRECISION);
        var power = z;
        var sum = z;
        var term = z;
        for (var n = 1; term.abs().compareTo(NEGLIGIBLE) > 0; n++) {
            power = power.multiply(square, PRECISION);
            term = power.divide(BigDecimal.valueOf(2L * n + 1), PRECISION);
            sum = sum.add(term, PRECISION);
        }
        return sum;
    }
}
