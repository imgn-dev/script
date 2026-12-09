package be.imgn.script.internal.runtime.support;

/// The math library of the language (design 7). Its results are the same on every JVM: each method uses only exact
/// operations or `StrictMath`, whose results the Java specification fixes bit for bit.
///
/// A transcendental function converts its `f32` arguments to `double` (exactly), calls `StrictMath` and rounds the
/// result to `float` once, which makes it faithfully rounded: less than one `float` ulp from the exact result.
public final class DeterministicMath {

    /// From this magnitude on, every `float` is an integer.
    private static final float FIRST_INTEGRAL_MAGNITUDE = 0x1p23f;

    private static final double HALF = 0.5;

    private DeterministicMath() {}

    /// Implements `x.isFinite()`: neither infinite nor NaN.
    public static boolean isFinite(float x) {
        return Float.isFinite(x);
    }

    /// `math.abs(x)` on `i32`: `abs(i32.min)` wraps to `i32.min`.
    public static int abs(int x) {
        return Math.abs(x);
    }

    /// `math.abs(x)` on `f32`: clears the sign bit.
    public static float abs(float x) {
        return Math.abs(x);
    }

    /// `math.min(a, b)` on `i32`.
    public static int min(int a, int b) {
        return Math.min(a, b);
    }

    /// `math.min(a, b)` on `f32`: NaN if either is NaN, and `-0.0` is less than `0.0`.
    public static float min(float a, float b) {
        return Math.min(a, b);
    }

    /// `math.max(a, b)` on `i32`.
    public static int max(int a, int b) {
        return Math.max(a, b);
    }

    /// `math.max(a, b)` on `f32`: NaN if either is NaN, and `0.0` is greater than `-0.0`.
    public static float max(float a, float b) {
        return Math.max(a, b);
    }

    /// `math.clamp(x, low, high)` on `i32`: `max(low, min(x, high))`, so `low` wins if `low > high`.
    public static int clamp(int x, int low, int high) {
        return Math.max(low, Math.min(x, high));
    }

    /// `math.clamp(x, low, high)` on `f32`, defined like that on `i32`.
    public static float clamp(float x, float low, float high) {
        return Math.max(low, Math.min(x, high));
    }

    /// `math.sign(x)` on `i32`: -1, 0 or 1.
    public static int sign(int x) {
        return Integer.signum(x);
    }

    /// `math.sign(x)` on `f32`: -1.0, 1.0, or `x` itself for a zero (keeping its sign) or NaN.
    public static float sign(float x) {
        return Math.signum(x);
    }

    /// `math.floor(x)`: the largest integer not above `x`.
    public static float floor(float x) {
        return (float) Math.floor(x);
    }

    /// `math.ceil(x)`: the smallest integer not below `x`.
    public static float ceil(float x) {
        return (float) Math.ceil(x);
    }

    /// `math.trunc(x)`: `x` without its fraction, rounded toward zero.
    public static float trunc(float x) {
        return (float) (x < 0 ? Math.ceil(x) : Math.floor(x));
    }

    /// `math.round(x)`: the nearest integer, halves away from zero; a result of zero keeps the sign of `x`.
    ///
    /// `|x| + 0.5` is exact in `double` for every `float` from 2⁻³⁰ to 2²³, and for smaller magnitudes its rounding
    /// cannot reach 1, so the floor of the sum is the exact result. From 2²³ on, `x` is already an integer.
    public static float round(float x) {
        if (!(Math.abs(x) < FIRST_INTEGRAL_MAGNITUDE)) {
            // Already an integer, or an infinity or NaN.
            return x;
        }
        return (float) Math.copySign(Math.floor(Math.abs((double) x) + HALF), x);
    }

    /// `math.sqrt(x)`: correctly rounded, NaN for a negative `x`.
    public static float sqrt(float x) {
        return (float) StrictMath.sqrt(x);
    }

    /// `math.pow(x, y)`: `x` raised to the power `y`.
    public static float pow(float x, float y) {
        return (float) StrictMath.pow(x, y);
    }

    /// `math.exp(x)`: e raised to the power `x`.
    public static float exp(float x) {
        return (float) StrictMath.exp(x);
    }

    /// `math.log(x)`: the natural logarithm of `x`.
    public static float log(float x) {
        return (float) StrictMath.log(x);
    }

    /// `math.sin(x)`, `x` in radians.
    public static float sin(float x) {
        return (float) StrictMath.sin(x);
    }

    /// `math.cos(x)`, `x` in radians.
    public static float cos(float x) {
        return (float) StrictMath.cos(x);
    }

    /// `math.tan(x)`, `x` in radians.
    public static float tan(float x) {
        return (float) StrictMath.tan(x);
    }

    /// `math.asin(x)`, in radians.
    public static float asin(float x) {
        return (float) StrictMath.asin(x);
    }

    /// `math.acos(x)`, in radians.
    public static float acos(float x) {
        return (float) StrictMath.acos(x);
    }

    /// `math.atan(x)`, in radians.
    public static float atan(float x) {
        return (float) StrictMath.atan(x);
    }

    /// `math.atan2(y, x)`: the angle of the point (`x`, `y`), in radians.
    public static float atan2(float y, float x) {
        return (float) StrictMath.atan2(y, x);
    }

    /// `math.hypot(x, y)`: the length of the vector (`x`, `y`), without intermediate overflow.
    public static float hypot(float x, float y) {
        return (float) StrictMath.hypot(x, y);
    }

    /// `math.lerp(a, b, t)`: exactly `a + (b - a) * t` in `f32` arithmetic, so `lerp(a, b, 1.0)` need not be `b`.
    public static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }
}
