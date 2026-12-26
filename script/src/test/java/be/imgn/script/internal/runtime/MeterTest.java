package be.imgn.script.internal.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import be.imgn.script.Engine;
import be.imgn.script.ResourceLimits;
import be.imgn.script.ScriptTrap;
import be.imgn.script.Source;
import be.imgn.script.TrapKind;
import be.imgn.script.Vm;
import be.imgn.script.internal.runtime.support.Meter;
import be.imgn.script.internal.runtime.support.Numbers;
import be.imgn.script.internal.runtime.support.ReturnRegisters;
import be.imgn.script.internal.runtime.support.Strings;
import be.imgn.script.internal.runtime.support.TextForms;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;
import java.util.function.IntUnaryOperator;
import org.junit.jupiter.api.Test;

class MeterTest {

    /// The weight of a loop body that makes the largest chunk charge 2³² steps.
    private static final int HEAVY_BODY = 1 << 20;

    /// The call depth of the VM tests, in units.
    private static final int CALL_DEPTH = 64;

    /// `down(n)` recurses `n` times; `back(n)` recurses `n` times, then calls the host function `host.back`.
    private static final String MODULE = """
            export fn down(n: i32) -> i32 {
                if n > 0 {
                    return down(n - 1) + 1;
                }
                return 0;
            }
            export fn back(n: i32) -> i32 {
                if n > 0 {
                    return back(n - 1) + 1;
                }
                host.back();
                return 0;
            }
            """;

    @Test
    void aBudgetOverAnIntTrapsAtTheChargeThatExceedsIt() {
        var meter = meter(Integer.MAX_VALUE + 10L, Integer.MAX_VALUE);

        meter.charge(5);
        meter.charge(Integer.MAX_VALUE);
        meter.enter(5, 0);
        var trap = catchThrowableOfType(ScriptTrap.class, () -> meter.charge(1));
        var again = catchThrowableOfType(ScriptTrap.class, () -> meter.chunk(0, 1));

        assertThat(trap.kind()).isEqualTo(TrapKind.EXECUTION_BUDGET_EXCEEDED);
        assertThat(trap.limit()).isEqualTo(OptionalLong.of(Integer.MAX_VALUE + 10L));
        assertThat(again).as("a budget trap leaves the share exhausted").isNotNull();
    }

    @Test
    void chunksDoubleUpToTheLargestAndChargeTheirProductInLong() {
        var meter = meter(ResourceLimits.UNLIMITED, Integer.MAX_VALUE);
        var chunks = new ArrayList<Integer>();

        var chunk = 0;
        for (var i = 0; i < 15; i++) {
            chunk = meter.chunk(chunk, 1);
            chunks.add(chunk);
        }
        var before = meter.stepsLeft();
        var largest = meter.chunk(chunk, HEAVY_BODY);

        assertThat(chunks).containsExactly(1, 2, 4, 8, 16, 32, 64, 128, 256, 512, 1024, 2048, 4096, 4096, 4096);
        assertThat(largest).isEqualTo(4096);
        assertThat(before - meter.stepsLeft()).isEqualTo(1L << 32);
    }

    @Test
    void aChunkTrapsWhenItsProductExceedsTheBudget() {
        var meter = meter(3L * HEAVY_BODY, Integer.MAX_VALUE);

        var first = meter.chunk(0, HEAVY_BODY);
        var second = meter.chunk(first, HEAVY_BODY);
        var trap = catchThrowableOfType(ScriptTrap.class, () -> meter.chunk(second, HEAVY_BODY));

        assertThat(meter.stepsLeft()).isNegative();
        assertThat(trap.limit()).isEqualTo(OptionalLong.of(3L * HEAVY_BODY));
    }

    @Test
    void anUnlimitedBudgetOutlastsAnyCall() {
        var meter = meter(ResourceLimits.UNLIMITED, Integer.MAX_VALUE);

        for (var i = 0; i < 1000; i++) {
            meter.charge(Integer.MAX_VALUE);
        }

        assertThat(meter.stepsLeft()).isEqualTo(Long.MAX_VALUE - 1000L * Integer.MAX_VALUE);
    }

    /// A loop that cannot leave early is charged its iterations times its weight before it starts, in `long`, and
    /// nothing when it runs no iteration (design EB2).
    @Test
    void aLoopChargedUpFrontIsChargedItsWholeProduct() {
        var meter = meter(3L * HEAVY_BODY, Integer.MAX_VALUE);

        meter.chargeIterations(0, HEAVY_BODY);
        meter.chargeIterations(-5, HEAVY_BODY);
        meter.chargeIterations(2, HEAVY_BODY);
        var left = meter.stepsLeft();
        var trap = catchThrowableOfType(ScriptTrap.class, () -> meter.chargeIterations(Integer.MAX_VALUE, HEAVY_BODY));

        assertThat(left).isEqualTo(HEAVY_BODY);
        assertThat(trap.kind()).isEqualTo(TrapKind.EXECUTION_BUDGET_EXCEEDED);
        assertThat(meter.stepsLeft()).isEqualTo(HEAVY_BODY - (long) Integer.MAX_VALUE * HEAVY_BODY);
    }

    @Test
    void theDepthTrapsPastTheCallDepthAndIsGivenBack() {
        // Two units, then a host entry's twelve, fill the depth.
        var meter = meter(ResourceLimits.UNLIMITED, 14);

        meter.enter(0, 2);
        var found = meter.enterHost();
        var trap = catchThrowableOfType(ScriptTrap.class, () -> meter.enter(0, 1));
        meter.restoreDepth(found);
        meter.leave(2);

        assertThat(found).isEqualTo(2);
        assertThat(trap.kind()).isEqualTo(TrapKind.CALL_DEPTH_EXCEEDED);
        assertThat(trap.limit()).isEqualTo(OptionalLong.of(14));
        assertThat(meter.depth()).isZero();
    }

    @Test
    void aGrantStartsAFreshShareUnderTheLimitsInForce() {
        var meter = meter(10, 5);

        meter.enter(10, 5);
        meter.setLimits(20, 6, Long.MAX_VALUE);
        meter.grant("next");

        assertThat(meter.stepsLeft()).isEqualTo(20);
        assertThat(meter.depth()).isZero();
    }

    @Test
    void everyExitOfAHostEntryRestoresTheDepth() {
        var exits = new ArrayList<String>();
        var calls = new Calls();
        var vm = Engine.builder().metering(true).build().newVm(_ -> {});
        vm.defineFunction("host.back", Runnable.class, () -> calls.back(exits));
        vm.load(Source.of("depth.script", MODULE));
        vm.setLimits(ResourceLimits.DEFAULT.withCallDepth(CALL_DEPTH));
        calls.down = vm.function("depth", "down", IntUnaryOperator.class);
        var back = vm.function("depth", "back", IntUnaryOperator.class);
        var deepest = deepest(calls.down);

        for (var exit : Exit.values()) {
            calls.exit = exit;
            var _ = catchThrowableOfType(Throwable.class, () -> back.applyAsInt(deepest / 2));
            assertDeepest(vm, calls.down, deepest);
        }

        assertThat(exits).containsExactly("RETURN", "TRAP", "ERROR", "NESTED trapped");
    }

    /// Returns the deepest `n` for which `down(n)` does not trap.
    private static int deepest(IntUnaryOperator down) {
        var n = 0;
        while (true) {
            try {
                var _ = down.applyAsInt(n + 1);
            } catch (ScriptTrap trap) {
                assertThat(trap.kind()).isEqualTo(TrapKind.CALL_DEPTH_EXCEEDED);
                return n;
            }
            n++;
        }
    }

    private static void assertDeepest(Vm vm, IntUnaryOperator down, int deepest) {
        assertThat(down.applyAsInt(deepest)).as("the depth of %s", vm).isEqualTo(deepest);
        var trap = catchThrowableOfType(ScriptTrap.class, () -> down.applyAsInt(deepest + 1));
        assertThat(trap.kind()).isEqualTo(TrapKind.CALL_DEPTH_EXCEEDED);
    }

    /// A growth of the VM size past its maximum traps before the change (milestone 8 design VS4): the size stays
    /// where it was, and a growth that reaches the maximum exactly still fits.
    @Test
    void aSizeIncreaseOverTheMaximumTrapsBeforeTheChange() {
        var meter = new Meter();
        meter.setLimits(ResourceLimits.UNLIMITED, Integer.MAX_VALUE, 100);
        meter.grant("greedy");
        meter.grow(60);

        var trap = catchThrowableOfType(ScriptTrap.class, () -> meter.grow(41));

        assertThat(trap.kind()).isEqualTo(TrapKind.VM_SIZE_EXCEEDED);
        assertThat(trap.limit()).isEqualTo(OptionalLong.of(100));
        assertThat(trap.getMessage()).isEqualTo("vm size exceeded (limit 100 bytes)");
        assertThat(meter.size()).isEqualTo(60);
        meter.grow(40);
        assertThat(meter.size()).isEqualTo(100);
    }

    /// A replacement checks only what it adds, and a shrink or the host's change never traps, even over the
    /// maximum, where a lowered limit or a restore can leave the size (design VS2, VS4).
    @Test
    void onlyAGrowthIsChecked() {
        var meter = new Meter();
        meter.setLimits(ResourceLimits.UNLIMITED, Integer.MAX_VALUE, 100);
        meter.grant(null);
        meter.adjust(150);
        meter.replace(50, 10);

        assertThat(meter.size()).isEqualTo(110);
        assertThat(catchThrowableOfType(ScriptTrap.class, () -> meter.replace(10, 11))
                        .kind())
                .isEqualTo(TrapKind.VM_SIZE_EXCEEDED);
        assertThat(meter.size()).isEqualTo(110);
        meter.shrink(20);
        assertThat(meter.size()).isEqualTo(90);
    }

    /// While the first phase of a restore builds a save's objects, the maximum is suspended; the walk that sets the
    /// size when the phase ends brings it back, so that a VM restored over its maximum traps at its first growth.
    @Test
    void aSuspendedMaximumComesBackWithTheWalkedSize() {
        var meter = new Meter();
        meter.setLimits(ResourceLimits.UNLIMITED, Integer.MAX_VALUE, 100);
        meter.grant(null);
        meter.suspendSizeCap();
        meter.grow(500);

        assertThat(meter.sizeCapSuspended()).isTrue();
        meter.resetSize(300);
        assertThat(meter.sizeCapSuspended()).isFalse();
        assertThat(meter.size()).isEqualTo(300);
        assertThat(catchThrowableOfType(ScriptTrap.class, () -> meter.grow(1)).kind())
                .isEqualTo(TrapKind.VM_SIZE_EXCEEDED);
    }

    /// Work in proportion to data is charged one step per 16 units, rounded up, and at least one (milestone 8
    /// design EB1, 4.3).
    @Test
    void workIsChargedOneStepPer16UnitsRoundedUp() {
        var meter = meter(1_000, Integer.MAX_VALUE);

        var charged = new ArrayList<Long>();
        for (var units : new long[] {0, 1, 16, 17, 32, 33}) {
            var before = meter.stepsLeft();
            meter.chargeWork(units);
            charged.add(before - meter.stepsLeft());
        }

        assertThat(charged).containsExactly(1L, 1L, 1L, 2L, 2L, 3L);
    }

    /// The metered string operations charge `length / 16` of the result, of the shorter or of the parsed string,
    /// and a search its worst case, `(n - m + 1) × m / 16` (milestone 8 design 4.3).
    @Test
    void stringOperationsChargeTheirLengthOver16() {
        var meter = meter(1_000_000, Integer.MAX_VALUE);
        var hundred = "a".repeat(100);
        var registers = new ReturnRegisters();

        assertThat(stepsOf(meter, () -> Strings.concatMetered(hundred, "b".repeat(28), meter)))
                .isEqualTo(8);
        assertThat(stepsOf(meter, () -> Strings.interpolateMetered(hundred, hundred, hundred, meter)))
                .isEqualTo(19);
        assertThat(stepsOf(meter, () -> Strings.interpolateMetered(new String[] {hundred, "x"}, meter)))
                .isEqualTo(7);
        assertThat(stepsOf(meter, () -> Strings.substringMetered(hundred, 10, 43, meter)))
                .isEqualTo(3);
        assertThat(stepsOf(meter, () -> Strings.trimMetered(" ".concat(hundred), meter)))
                .isEqualTo(7);
        assertThat(stepsOf(meter, () -> Strings.equalsMetered(hundred, "a".repeat(40), meter)))
                .isEqualTo(3);
        assertThat(stepsOf(meter, () -> Strings.compareToMetered(hundred, hundred, meter)))
                .isEqualTo(7);
        assertThat(stepsOf(meter, () -> Strings.startsWithMetered(hundred, "a".repeat(17), meter)))
                .isEqualTo(2);
        assertThat(stepsOf(meter, () -> Strings.containsMetered(hundred, "a".repeat(10), meter)))
                .isEqualTo(57);
        assertThat(stepsOf(meter, () -> Strings.indexOfMetered("ab", hundred, meter)))
                .isEqualTo(1);
        assertThat(stepsOf(meter, () -> TextForms.quotedMetered(hundred, meter)))
                .isEqualTo(7);
        assertThat(stepsOf(meter, () -> Numbers.parseI32Metered(registers, "1".repeat(33), meter)))
                .isEqualTo(3);
    }

    /// A string operation that does not fit in the budget traps before it builds anything.
    @Test
    void aStringOperationTrapsBeforeItsWork() {
        var meter = meter(5, Integer.MAX_VALUE);
        var hundred = "a".repeat(100);

        var trap = catchThrowableOfType(ScriptTrap.class, () -> Strings.concatMetered(hundred, hundred, meter));

        assertThat(trap.kind()).isEqualTo(TrapKind.EXECUTION_BUDGET_EXCEEDED);
    }

    /// An allocation is charged before it is made, and the one that would pass the allocation budget traps with
    /// its limit in bytes and nothing built (milestone 8 design AL2, AL3): a concatenation of 100 units costs
    /// `48 + 2 × 100` bytes, and the budget runs out at the fifth.
    @Test
    void anAllocationIsChargedBeforeItIsMade() {
        var meter = allocationMeter(1_000, Integer.MAX_VALUE, Integer.MAX_VALUE);
        var fifty = "a".repeat(50);

        for (var i = 0; i < 4; i++) {
            assertThat(Strings.concatMetered(fifty, fifty, meter)).hasSize(100);
        }
        assertThat(meter.bytesLeft()).isEqualTo(1_000 - 4 * (48 + 200));
        var trap = catchThrowableOfType(ScriptTrap.class, () -> Strings.concatMetered(fifty, fifty, meter));

        assertThat(trap.kind()).isEqualTo(TrapKind.ALLOCATION_BUDGET_EXCEEDED);
        assertThat(trap.getMessage()).isEqualTo("allocation budget exceeded (limit 1000 bytes)");
        assertThat(meter.bytesLeft()).isNegative();
        meter.grant(null);
        assertThat(meter.bytesLeft()).isEqualTo(1_000);
    }

    /// The caps compare lengths in `long`, before anything is built (milestone 8 design AL7): a length past
    /// `Integer.MAX_VALUE` traps as any length over the cap, and a length at the cap fits.
    @Test
    void theCapsAreCheckedInLong() {
        var meter = allocationMeter(ResourceLimits.UNLIMITED, 1_000, 2_000);

        meter.checkCollectionLength(1_000);
        meter.checkStringLength(2_000);
        for (var length : new long[] {1_001, Integer.MAX_VALUE + 1L, Long.MAX_VALUE}) {
            assertThat(catchThrowableOfType(ScriptTrap.class, () -> meter.checkCollectionLength(length))
                            .getMessage())
                    .isEqualTo("collection too large (limit 1000 elements)");
        }
        for (var length : new long[] {2_001, Integer.MAX_VALUE + 1L, Long.MAX_VALUE}) {
            assertThat(catchThrowableOfType(ScriptTrap.class, () -> meter.checkStringLength(length))
                            .getMessage())
                    .isEqualTo("string too large (limit 2000 units)");
        }
        var huge = "a".repeat(1_500);
        assertThat(catchThrowableOfType(ScriptTrap.class, () -> Strings.concatMetered(huge, huge, meter))
                        .kind())
                .isEqualTo(TrapKind.STRING_TOO_LARGE);
    }

    private static Meter allocationMeter(long allocationBudget, int maxCollectionLength, int maxStringLength) {
        var meter = meter(ResourceLimits.UNLIMITED, Integer.MAX_VALUE);
        meter.setAllocationLimits(allocationBudget, maxCollectionLength, maxStringLength);
        meter.grant(null);
        return meter;
    }

    private static long stepsOf(Meter meter, Runnable operation) {
        var before = meter.stepsLeft();
        operation.run();
        return before - meter.stepsLeft();
    }

    private static Meter meter(long executionBudget, int callDepth) {
        var meter = new Meter();
        meter.setLimits(executionBudget, callDepth, Long.MAX_VALUE);
        meter.grant(null);
        return meter;
    }

    /// How the host function `host.back` ends.
    private enum Exit {
        RETURN,
        TRAP,
        ERROR,
        NESTED
    }

    /// The host function `host.back`, which ends as [#exit] says.
    private static final class Calls {

        private Exit exit = Exit.RETURN;

        private IntUnaryOperator down = n -> n;

        void back(List<String> exits) {
            exits.add(exit.name());
            switch (exit) {
                case TRAP -> {
                    var _ = down.applyAsInt(CALL_DEPTH * 2);
                }
                case ERROR -> throw new HostError();
                case NESTED -> {
                    // The nested entry shares the depth of the call below it, about half the call depth already.
                    var trap = catchThrowableOfType(ScriptTrap.class, () -> down.applyAsInt(CALL_DEPTH));
                    exits.set(exits.size() - 1, exit.name() + (trap != null ? " trapped" : " ran"));
                }
                default -> {
                    // A return ends normally.
                }
            }
        }
    }

    /// An error a host function throws.
    private static final class HostError extends Error {

        private static final long serialVersionUID = 1L;
    }
}
