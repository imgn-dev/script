package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;

class ResourceLimitsTest {

    private static final long UNLIMITED = ResourceLimits.UNLIMITED;

    /// The longest collection and string of `NONE` and `DEFAULT`: the largest array the JVM allocates.
    private static final int LONGEST = Integer.MAX_VALUE - 8;

    @Test
    void noneTurnsEveryLimitOff() {
        assertThat(ResourceLimits.NONE)
                .isEqualTo(new ResourceLimits(
                        UNLIMITED,
                        UNLIMITED,
                        Integer.MAX_VALUE,
                        LONGEST,
                        LONGEST,
                        Integer.MAX_VALUE,
                        Integer.MAX_VALUE,
                        UNLIMITED));
        assertThat(UNLIMITED).isEqualTo(Long.MAX_VALUE);
    }

    @Test
    void theDefaultLimitsOnlyTheCallDepthTheSubscriptionsAndTheCoroutines() {
        assertThat(ResourceLimits.DEFAULT)
                .isEqualTo(new ResourceLimits(UNLIMITED, UNLIMITED, 4096, LONGEST, LONGEST, 65_536, 65_536, UNLIMITED));
    }

    @Test
    void eachWitherChangesItsComponentOnly() {
        var limits = new ResourceLimits(10, 20, 30, 40, 50, 55, 58, 60);

        assertThat(limits.withExecutionBudget(1)).isEqualTo(new ResourceLimits(1, 20, 30, 40, 50, 55, 58, 60));
        assertThat(limits.withAllocationBudget(2)).isEqualTo(new ResourceLimits(10, 2, 30, 40, 50, 55, 58, 60));
        assertThat(limits.withCallDepth(3)).isEqualTo(new ResourceLimits(10, 20, 3, 40, 50, 55, 58, 60));
        assertThat(limits.withMaxCollectionLength(4)).isEqualTo(new ResourceLimits(10, 20, 30, 4, 50, 55, 58, 60));
        assertThat(limits.withMaxStringLength(5)).isEqualTo(new ResourceLimits(10, 20, 30, 40, 5, 55, 58, 60));
        assertThat(limits.withMaxVmSize(6)).isEqualTo(new ResourceLimits(10, 20, 30, 40, 50, 55, 58, 6));
        assertThat(limits.withMaxSubscriptions(7)).isEqualTo(new ResourceLimits(10, 20, 30, 40, 50, 7, 58, 60));
        assertThat(limits.withMaxCoroutines(8)).isEqualTo(new ResourceLimits(10, 20, 30, 40, 50, 55, 8, 60));
        assertThat(limits).isEqualTo(new ResourceLimits(10, 20, 30, 40, 50, 55, 58, 60));
    }

    @Test
    void everyLimitMustBePositive() {
        assertNotPositive(limits -> limits.withExecutionBudget(0), "executionBudget must be positive: 0");
        assertNotPositive(limits -> limits.withExecutionBudget(-1), "executionBudget must be positive: -1");
        assertNotPositive(limits -> limits.withAllocationBudget(-1), "allocationBudget must not be negative: -1");
        assertNotPositive(limits -> limits.withCallDepth(0), "callDepth must be positive: 0");
        assertNotPositive(limits -> limits.withMaxCollectionLength(0), "maxCollectionLength must be positive: 0");
        assertNotPositive(limits -> limits.withMaxStringLength(-2), "maxStringLength must be positive: -2");
        assertNotPositive(limits -> limits.withMaxVmSize(0), "maxVmSize must be positive: 0");
        assertNotPositive(limits -> limits.withMaxSubscriptions(0), "maxSubscriptions must be positive: 0");
        assertNotPositive(limits -> limits.withMaxCoroutines(0), "maxCoroutines must be positive: 0");
        assertThat(new ResourceLimits(1, 1, 1, 1, 1, 1, 1, 1)).isEqualTo(new ResourceLimits(1, 1, 1, 1, 1, 1, 1, 1));
    }

    /// An allocation budget of 0 is a limit, not a mistake: every call that charges a byte traps.
    @Test
    void theAllocationBudgetMayBeZero() {
        assertThat(ResourceLimits.DEFAULT.withAllocationBudget(0).allocationBudget())
                .isZero();
    }

    private static void assertNotPositive(UnaryOperator<ResourceLimits> change, String message) {
        assertThatThrownBy(() -> change.apply(ResourceLimits.DEFAULT))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(message);
    }
}
