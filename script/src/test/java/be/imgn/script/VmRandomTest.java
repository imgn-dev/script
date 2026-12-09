package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntSupplier;
import java.util.function.IntUnaryOperator;
import org.junit.jupiter.api.Test;

/// The VM's random generator seen from the host (milestone 2 design 8.3): `vm.random()`, its argument checks, and
/// the one sequence that the host, host functions and scripts share.
class VmRandomTest {

    private final List<String> printed = new ArrayList<>();
    private final Engine engine = Engine.create();
    private final Vm vm = engine.newVm(printed::add);

    @Test
    void eachVmHasOneGenerator() {
        assertThat(vm.random())
                .isSameAs(vm.random())
                .isNotSameAs(engine.newVm(_ -> {}).random());
    }

    @Test
    void aNewVmsGeneratorIsSeededWithZero() {
        var seededWithZero = engine.newVm(_ -> {}).random();
        seededWithZero.seed(0);
        var seededWithOne = engine.newVm(_ -> {}).random();
        seededWithOne.seed(1);

        var draws = draws(vm.random());

        assertThat(draws).isEqualTo(draws(seededWithZero)).isNotEqualTo(draws(seededWithOne));
    }

    @Test
    void seedingRestartsTheSequence() {
        vm.random().seed(42);
        var first = draws(vm.random());

        vm.random().seed(42);

        assertThat(draws(vm.random())).isEqualTo(first);
    }

    @Test
    void theGeneratorsOfTwoVmsAreIndependent() {
        var other = engine.newVm(_ -> {});
        draws(other.random());

        assertThat(draws(vm.random())).isEqualTo(draws(engine.newVm(_ -> {}).random()));
    }

    @Test
    void resultsStayInTheirRanges() {
        var random = vm.random();
        for (var draw = 0; draw < 1000; draw++) {
            assertThat(random.nextI32(6)).isBetween(0, 5);
            assertThat(random.nextF32()).isGreaterThanOrEqualTo(0f).isLessThan(1f);
            assertThat(random.rangeI32(-3, 3)).isBetween(-3, 3);
            assertThat(random.rangeF32(-0.5f, 0.5f)).isBetween(-0.5f, 0.5f);
        }
        assertThat(random.rangeI32(7, 7)).isEqualTo(7);
        assertThat(random.rangeF32(2.5f, 2.5f)).isEqualTo(2.5f);
        random.rangeI32(Integer.MIN_VALUE, Integer.MAX_VALUE);
    }

    /// The host gets an [IllegalArgumentException] where a script would trap, and the rejected call draws nothing.
    @Test
    void invalidArgumentsAreRejectedBeforeDrawing() {
        var random = vm.random();

        assertThatThrownBy(() -> random.nextI32(0))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("the bound must be positive: 0");
        assertThatThrownBy(() -> random.nextI32(-6))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("the bound must be positive: -6");
        assertThatThrownBy(() -> random.rangeI32(6, 1))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("the minimum 6 is greater than the maximum 1");
        assertThatThrownBy(() -> random.rangeF32(1f, 0f))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("the minimum 1.0 is not at most the maximum 0.0");
        assertThatThrownBy(() -> random.rangeF32(Float.NaN, 1f))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("the minimum NaN is not at most the maximum 1.0");
        assertThatThrownBy(() -> random.rangeF32(0f, Float.NaN))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("the minimum 0.0 is not at most the maximum NaN");
        assertThatThrownBy(() -> random.rangeF32(-Float.MAX_VALUE, Float.MAX_VALUE))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage(
                        "the range from -3.4028235E38 to 3.4028235E38 is too wide: its width is not a finite float");
        assertThatThrownBy(() -> random.rangeF32(0f, Float.POSITIVE_INFINITY))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("is too wide");
        assertThat(draws(random)).isEqualTo(draws(engine.newVm(_ -> {}).random()));
    }

    /// Scripts, a host function and the host draw from one sequence: interleaved, they give the results of the same
    /// calls made by the host alone.
    @Test
    void scriptsHostFunctionsAndTheHostShareOneSequence() {
        vm.random().seed(7);
        vm.defineFunction(
                "rollDie", IntUnaryOperator.class, sides -> vm.random().rangeI32(1, sides));
        vm.load(Source.of("game.script", """
                print(random.range(1, 6));
                print(rollDie(6));
                export fn roll() -> i32 { return random.range(1, 6); }
                """));
        var roll = vm.function("game", "roll", IntSupplier.class);
        var results = new ArrayList<>(printed.stream().map(Integer::valueOf).toList());
        results.add(vm.random().rangeI32(1, 6));
        results.add(roll.getAsInt());

        var alone = engine.newVm(_ -> {}).random();
        alone.seed(7);
        var expected = List.of(alone.rangeI32(1, 6), alone.rangeI32(1, 6), alone.rangeI32(1, 6), alone.rangeI32(1, 6));
        assertThat(results).isEqualTo(expected);
    }

    @Test
    void scriptsTrapOnInvalidArguments() {
        assertThatThrownBy(() -> vm.load(Source.of("game.script", "print(random.nextI32(0));")))
                .isInstanceOfSatisfying(
                        ScriptTrap.class, trap -> assertThat(trap.kind()).isEqualTo(TrapKind.INVALID_ARGUMENT));
    }

    /// Ten draws of each method.
    private static List<Object> draws(VmRandom random) {
        var draws = new ArrayList<Object>();
        for (var draw = 0; draw < 10; draw++) {
            draws.add(random.nextI32(1000));
            draws.add(random.nextF32());
            draws.add(random.rangeI32(-50, 50));
            draws.add(random.rangeF32(-1f, 1f));
        }
        return draws;
    }
}
