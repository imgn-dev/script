package be.imgn.script.internal.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.internal.runtime.support.TickClock;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;

/// The arithmetic of a clock in ticks: a wait of seconds lasts the whole number of ticks nearest to its exact
/// value, a half rounded up, at least one; no wait, NaN and negative waits last none; the deadlines saturate at
/// [TickClock#NEVER].
class TickClockTest {

    private static final int RATE = 60;

    @Test
    void secondsRoundToTheNearestTickAHalfUp() {
        assertThat(TickClock.ticksOf(0.5f, RATE)).isEqualTo(30);
        assertThat(TickClock.ticksOf(1f, RATE)).isEqualTo(60);
        // 0.1f is 0.100000001490116..., 6.0000000894... ticks: 6, not 7.
        assertThat(TickClock.ticksOf(0.1f, RATE)).isEqualTo(6);
        assertThat(TickClock.ticksOf(1f / 60, RATE)).isEqualTo(1);
        assertThat(TickClock.ticksOf(0.25f, 2)).isEqualTo(1);
        assertThat(TickClock.ticksOf(0.75f, 2)).isEqualTo(2);
        assertThat(TickClock.ticksOf(1.25f, 2)).isEqualTo(3);
        assertThat(TickClock.ticksOf(0.2f, 1)).isEqualTo(1);
    }

    @Test
    void aPositiveWaitLastsAtLeastOneTick() {
        assertThat(TickClock.ticksOf(Float.MIN_VALUE, RATE)).isEqualTo(1);
        assertThat(TickClock.ticksOf(Float.MIN_NORMAL, 1)).isEqualTo(1);
        assertThat(TickClock.ticksOf(0.001f, RATE)).isEqualTo(1);
    }

    @Test
    void noNegativeOrNanWaitLastsNoTick() {
        assertThat(TickClock.ticksOf(0f, RATE)).isZero();
        assertThat(TickClock.ticksOf(-0f, RATE)).isZero();
        assertThat(TickClock.ticksOf(-1f, RATE)).isZero();
        assertThat(TickClock.ticksOf(Float.NEGATIVE_INFINITY, RATE)).isZero();
        assertThat(TickClock.ticksOf(Float.NaN, RATE)).isZero();
    }

    @Test
    void anInfiniteOrHugeWaitNeverEnds() {
        assertThat(TickClock.ticksOf(Float.POSITIVE_INFINITY, RATE)).isEqualTo(TickClock.NEVER);
        assertThat(TickClock.ticksOf(Float.MAX_VALUE, 1)).isEqualTo(TickClock.NEVER);
        assertThat(TickClock.ticksOf(0x1p63f, 1)).isEqualTo(TickClock.NEVER);
        assertThat(TickClock.ticksOf(0x1p62f, 1)).isEqualTo(1L << 62);
        assertThat(TickClock.ticksOf(0x1p62f, 2)).isEqualTo(TickClock.NEVER);
        assertThat(TickClock.ticksOf(0x1p30f, Integer.MAX_VALUE)).isEqualTo((long) Integer.MAX_VALUE << 30);
    }

    @Test
    void everyWaitIsTheExactValueRounded() {
        var random = new SplittableRandom(42);
        for (var index = 0; index < 100_000; index++) {
            var seconds = Float.intBitsToFloat(random.nextInt(0, 0x5F00_0000));
            var rate = index % 2 == 0 ? random.nextInt(1, 1000) : random.nextInt(1, Integer.MAX_VALUE);

            assertThat(TickClock.ticksOf(seconds, rate))
                    .as("%s at %s", seconds, rate)
                    .isEqualTo(exact(seconds, rate));
        }
    }

    @Test
    void deadlinesSaturate() {
        assertThat(TickClock.deadline(10, 5)).isEqualTo(15);
        assertThat(TickClock.deadline(10, TickClock.NEVER)).isEqualTo(TickClock.NEVER);
        assertThat(TickClock.deadline(Long.MAX_VALUE - 5, 5)).isEqualTo(TickClock.NEVER);
        assertThat(TickClock.deadline(Long.MAX_VALUE - 5, 4)).isEqualTo(Long.MAX_VALUE - 1);
    }

    /// The reference: the exact product rounded half up in decimal arithmetic, at least 1, [TickClock#NEVER] past
    /// a `long`.
    private static long exact(float seconds, int rate) {
        if (!(seconds > 0)) {
            return 0;
        }
        var ticks = new BigDecimal(seconds)
                .multiply(BigDecimal.valueOf(rate))
                .setScale(0, RoundingMode.HALF_UP)
                .toBigInteger();
        if (ticks.compareTo(BigInteger.valueOf(Long.MAX_VALUE)) >= 0) {
            return TickClock.NEVER;
        }
        return Math.max(1, ticks.longValueExact());
    }
}
