package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;
import java.util.function.IntSupplier;
import java.util.function.IntUnaryOperator;
import org.junit.jupiter.api.Test;

class MeteringSwitchTest {

    private static final String MESSAGE = "resource limits need an engine built with metering(true)";

    /// A module whose `spin(n)` runs a loop of `n` iterations and whose `tighten()` sets a budget of 100 steps on
    /// its VM through the host function `tighten`, then loops past it.
    private static final String MODULE = """
            export fn spin(n: i32) -> i32 {
                var i = 0;
                while i < n {
                    i += 1;
                }
                return i;
            }
            export fn tighten() -> i32 {
                host.tighten();
                return spin(10000);
            }
            """;

    @Test
    void anUnmeteredEngineRefusesEveryLimitButNone() {
        var budget = Engine.builder().limits(ResourceLimits.NONE.withExecutionBudget(100));
        var depth = Engine.builder().limits(ResourceLimits.DEFAULT);
        var vm = Engine.builder().limits(ResourceLimits.NONE).build().newVm(_ -> {});

        assertThatThrownBy(budget::build)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(MESSAGE);
        assertThatThrownBy(depth::build)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(MESSAGE);
        assertThatThrownBy(() -> vm.setLimits(ResourceLimits.DEFAULT))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(MESSAGE);
        vm.setLimits(ResourceLimits.NONE);
        assertThat(vm.limits()).isEqualTo(ResourceLimits.NONE);
    }

    @Test
    void anEngineIsUnmeteredUnlessBuiltWithMetering() {
        var unmetered = Engine.create();
        var metered = Engine.builder().metering(true).build();

        assertThat(unmetered.metering()).isFalse();
        assertThat(unmetered.newVm(_ -> {}).limits()).isEqualTo(ResourceLimits.NONE);
        assertThat(metered.metering()).isTrue();
        assertThat(metered.newVm(_ -> {}).limits()).isEqualTo(ResourceLimits.DEFAULT);
    }

    @Test
    void theLimitsOfTheBuilderAreThoseOfEveryNewVm() {
        var limits = ResourceLimits.DEFAULT.withExecutionBudget(1000);
        var engine = Engine.builder().metering(true).limits(limits).build();

        assertThat(engine.newVm(_ -> {}).limits()).isEqualTo(limits);
        assertThat(engine.newVm(_ -> {}).limits()).isEqualTo(limits);
    }

    @Test
    void aBudgetTrapsTheCallThatExceedsIt() {
        var vm = Engine.builder().metering(true).build().newVm(_ -> {});
        vm.defineFunction("host.tighten", Runnable.class, () -> {});
        vm.load(Source.of("loops.script", MODULE));
        var spin = vm.function("loops", "spin", IntUnaryOperator.class);
        vm.setLimits(ResourceLimits.DEFAULT.withExecutionBudget(1000));

        var trap = catchThrowableOfType(ScriptTrap.class, () -> spin.applyAsInt(100_000));

        assertThat(spin.applyAsInt(10)).isEqualTo(10);
        assertThat(trap.kind()).isEqualTo(TrapKind.EXECUTION_BUDGET_EXCEEDED);
        assertThat(trap.limit()).isEqualTo(OptionalLong.of(1000));
        assertThat(trap.budgetOwner()).isEmpty();
        assertThat(trap.moduleName()).isEqualTo("loops");
    }

    @Test
    void limitsSetDuringACallApplyFromTheNextCall() {
        var calls = new ArrayList<String>();
        var vm = Engine.builder().metering(true).build().newVm(_ -> {});
        vm.defineFunction("host.tighten", Runnable.class, () -> {
            calls.add("tighten");
            vm.setLimits(ResourceLimits.DEFAULT.withExecutionBudget(100));
        });
        vm.load(Source.of("loops.script", MODULE));
        var tighten = vm.function("loops", "tighten", IntSupplier.class);

        var first = tighten.getAsInt();
        var trap = catchThrowableOfType(ScriptTrap.class, () -> tighten.getAsInt());

        assertThat(first).isEqualTo(10000);
        assertThat(trap.kind()).isEqualTo(TrapKind.EXECUTION_BUDGET_EXCEEDED);
        assertThat(calls).isEqualTo(List.of("tighten", "tighten"));
    }
}
