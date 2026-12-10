package be.imgn.script.internal.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.internal.runtime.support.Numbers;
import be.imgn.script.internal.runtime.support.ReturnRegisters;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// `i32.parse` and `f32.parse` (milestone 4 design 3.6): their grammars, the bounds of `i32`, the rounding of
/// `f32`, and the round trip of every text form of `docs/language/06-expressions.md` 6.10.
class NumbersTest {

    private static final int SOME = 0;
    private static final int NONE = 1;

    /// How many digits past the last digit of an exact decimal the decimals just below and above it go.
    private static final int EXTRA_DIGITS = 30;

    /// Floats whose text forms must parse back to themselves: zeros, subnormals, the bounds of the normal range,
    /// `f32.max`, values whose shortest text form has an exponent, and others with many digits.
    private static final float[] ROUND_TRIPS = {
        0f,
        -0f,
        Float.MIN_VALUE,
        -Float.MIN_VALUE,
        3 * Float.MIN_VALUE,
        Float.MIN_NORMAL,
        Math.nextDown(Float.MIN_NORMAL),
        Math.nextUp(Float.MIN_NORMAL),
        Float.MAX_VALUE,
        -Float.MAX_VALUE,
        Math.nextDown(Float.MAX_VALUE),
        Math.ulp(1f),
        0.1f,
        1f / 3,
        2f / 3,
        1e-3f,
        1e7f,
        1e10f,
        123456.79f,
        16777216f,
        16777218f,
        Math.nextUp(1f),
        Math.nextDown(1f),
        (float) Math.PI,
        Float.POSITIVE_INFINITY,
        Float.NEGATIVE_INFINITY
    };

    private final ReturnRegisters registers = new ReturnRegisters();

    @ParameterizedTest
    @ValueSource(strings = {"0", "7", "42", "-17", "-0", "007", "-007", "2147483647", "-2147483648"})
    void parsesIntegers(String text) {
        assertI32(text, Integer.parseInt(text));
    }

    @Test
    void acceptsLeadingZerosBeyondTenDigits() {
        assertI32("000000000002147483647", Integer.MAX_VALUE);
        assertI32("-000000000002147483648", Integer.MIN_VALUE);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "-",
                "+1",
                "+",
                " 1",
                "1 ",
                "1-",
                "--1",
                "1.0",
                "1e3",
                "0x10",
                "1_000",
                "2147483648",
                "-2147483649",
                "4294967296",
                "99999999999999999999999999",
                "-99999999999999999999999999",
                // Arabic-Indic and fullwidth digits, which `Integer.parseInt` accepts.
                "١٢",
                "１２"
            })
    void rejectsWhatIsNotAnI32(String text) {
        assertThat(Numbers.parseI32(registers, text)).isEqualTo(NONE);
        assertThat(registers.getInt(0)).isZero();
    }

    @Test
    void writesZeroForNoneOverAnEarlierValue() {
        assertThat(Numbers.parseI32(registers, "5")).isEqualTo(SOME);
        assertThat(Numbers.parseI32(registers, "x")).isEqualTo(NONE);
        assertThat(registers.getInt(0)).isZero();
        assertThat(Numbers.parseF32(registers, "5")).isEqualTo(SOME);
        assertThat(Numbers.parseF32(registers, "x")).isEqualTo(NONE);
        assertThat(Float.floatToRawIntBits(registers.getFloat(0))).isZero();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "0",
                "-0",
                "1",
                "-2",
                "1.5",
                "-0.0",
                "0.1",
                "007.50",
                "1e3",
                "1E3",
                "1e+3",
                "1e-3",
                "2.5E-3",
                "1.0E10",
                "1e0000000000000000000000000001",
                "1e60",
                "-1e60",
                "1e-60",
                "1e99999999999",
                "1e-99999999999",
                "3.4028235E38",
                "3.4028236E38",
                "1.4E-45",
                "7.0E-46",
                "1.17549435E-38"
            })
    void parsesDecimalsAsJavaDoes(String text) {
        assertF32(text, Float.parseFloat(text));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "-",
                ".5",
                "-.5",
                "5.",
                "5.e3",
                "+1",
                "+1.5",
                " 1",
                "1 ",
                "1e",
                "1E",
                "1e+",
                "1e-",
                "1e1.5",
                "1f",
                "1d",
                "1.5F",
                "0x1p3",
                "1,5",
                "1..5",
                "--1",
                "e3",
                "nan",
                "NAN",
                "-NaN",
                "+NaN",
                "infinity",
                "Inf",
                "+Infinity",
                "Infinity ",
                // Arabic-Indic and fullwidth digits.
                "١.٥",
                "１.５",
                "1e١"
            })
    void rejectsWhatIsNotAnF32(String text) {
        assertThat(Numbers.parseF32(registers, text)).isEqualTo(NONE);
        assertThat(Float.floatToRawIntBits(registers.getFloat(0))).isZero();
    }

    @Test
    void parsesTheSpecialValues() {
        assertThat(Numbers.parseF32(registers, "NaN")).isEqualTo(SOME);
        assertThat(registers.getFloat(0)).isNaN();
        assertF32("Infinity", Float.POSITIVE_INFINITY);
        assertF32("-Infinity", Float.NEGATIVE_INFINITY);
    }

    @Test
    void readsBackEveryTextForm() {
        for (var x : ROUND_TRIPS) {
            assertF32(Float.toString(x), x);
        }
        assertThat(Numbers.parseF32(registers, Float.toString(Float.NaN))).isEqualTo(SOME);
        assertThat(registers.getFloat(0)).isNaN();
    }

    @Test
    void readsBackTheTextFormsOfEveryPowerOfTwo() {
        for (var exponent = -149; exponent <= 127; exponent++) {
            var x = Math.scalb(1f, exponent);
            assertF32(Float.toString(x), x);
            assertF32(Float.toString(-x), -x);
        }
    }

    /// The exact decimal halfway between two adjacent floats rounds to the one whose last bit is zero; a decimal
    /// past it by one unit in its last place rounds away from it, however many digits that takes.
    @Test
    void roundsHalfwayCasesToEven() {
        assertHalfway(1f, Math.nextUp(1f), 1f);
        assertHalfway(Math.nextUp(1f), Math.nextUp(Math.nextUp(1f)), Math.nextUp(Math.nextUp(1f)));
        assertHalfway(0f, Float.MIN_VALUE, 0f);
        assertHalfway(Float.MIN_VALUE, 2 * Float.MIN_VALUE, 2 * Float.MIN_VALUE);
        assertHalfway(Math.nextDown(Float.MIN_NORMAL), Float.MIN_NORMAL, Float.MIN_NORMAL);
        assertHalfway(16777216f, 16777218f, 16777216f);
        assertHalfway(16777218f, 16777220f, 16777220f);
    }

    /// The decimal halfway between `f32.max` and the next power of two rounds to infinity; below it, to `f32.max`.
    @Test
    void roundsToInfinityFromHalfwayPastTheLargestFloat() {
        var halfway = new BigDecimal(Float.MAX_VALUE).add(new BigDecimal(Math.ulp(Float.MAX_VALUE) / 2.0));
        assertF32(halfway.toPlainString(), Float.POSITIVE_INFINITY);
        assertF32(justBelow(halfway), Float.MAX_VALUE);
    }

    /// Checks that the exact decimal halfway between `low` and `high` parses to `even`, and that the decimals just
    /// below and just above it parse to `low` and `high`.
    private void assertHalfway(float low, float high, float even) {
        // A double holds the midpoint of two floats exactly, and BigDecimal(double) writes it out exactly.
        var halfway = new BigDecimal(((double) low + high) / 2);
        assertF32(halfway.toPlainString(), even);
        assertF32(justAbove(halfway), high);
        assertF32(justBelow(halfway), low);
    }

    /// Returns the text of a decimal just below `value`, a positive decimal, by far less than a float's spacing.
    private static String justBelow(BigDecimal value) {
        return value.subtract(tinyStepAt(value)).toPlainString();
    }

    /// Returns the text of a decimal just above `value`, a positive decimal, by far less than a float's spacing.
    private static String justAbove(BigDecimal value) {
        return value.add(tinyStepAt(value)).toPlainString();
    }

    /// Returns a step thirty digits past the last digit of `value`, so that the decimals one step away take that
    /// many more digits.
    private static BigDecimal tinyStepAt(BigDecimal value) {
        return BigDecimal.ONE.movePointLeft(Math.max(value.scale(), 0) + EXTRA_DIGITS);
    }

    private void assertI32(String text, int expected) {
        assertThat(Numbers.parseI32(registers, text)).as(text).isEqualTo(SOME);
        assertThat(registers.getInt(0)).as(text).isEqualTo(expected);
    }

    private void assertF32(String text, float expected) {
        assertThat(Numbers.parseF32(registers, text)).as(text).isEqualTo(SOME);
        assertThat(Float.floatToRawIntBits(registers.getFloat(0)))
                .as(text)
                .isEqualTo(Float.floatToRawIntBits(expected));
    }
}
