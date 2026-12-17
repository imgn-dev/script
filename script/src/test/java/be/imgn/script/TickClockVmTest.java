package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.internal.runtime.VmInvariants;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/// A VM whose clock counts ticks ([Engine.Builder#ticksPerSecond(int)]): the engine's setting, the advancing
/// methods each clock refuses, the count of ticks, a call of many ticks that a trap ends, the determinism of the
/// clock across VMs, saves and restores, and a rollback that puts the clock back.
@Timeout(value = 30, unit = TimeUnit.SECONDS)
class TickClockVmTest {

    private static final int RATE = 60;

    /// Coroutines that print the tick they resume on: after 1 tick, 0.5 seconds (30 ticks), 0.1 seconds (6), the
    /// next tick and 1000 ticks.
    private static final String TIMED = """
            var tick = 0;
            export fn count() { tick = tick + 1; }
            coroutine fn timed(label: string, seconds: f32) {
                wait seconds;
                print("${label} ${tick}");
            }
            coroutine fn counted(label: string, ticks: i64) {
                wait ticks ticks;
                print("${label} ${tick}");
            }
            start counted("one", 1i64);
            start timed("half", 0.5);
            start timed("tenth", 0.1);
            start timed("next", 0.0);
            start counted("long", 1000i64);
            """;

    private final List<String> printed = new ArrayList<>();

    @Test
    void theEngineKeepsItsTickRate() {
        assertThat(Engine.builder().build().ticksPerSecond()).isEqualTo(OptionalInt.empty());
        assertThat(Engine.builder().ticksPerSecond(RATE).build().ticksPerSecond())
                .isEqualTo(OptionalInt.of(RATE));
        assertThatThrownBy(() -> Engine.builder().ticksPerSecond(0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("ticksPerSecond must be positive, not 0");
        assertThatThrownBy(() -> Engine.builder().ticksPerSecond(-1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("ticksPerSecond must be positive, not -1");
    }

    @Test
    void eachClockRefusesTheOthersAdvance() {
        var ticking = Engine.builder().ticksPerSecond(RATE).build().newVm(printed::add);
        var seconds = Engine.builder().build().newVm(printed::add);

        assertThatThrownBy(() -> ticking.advance(0.5f))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("this VM's clock counts 60 ticks per second: advance it with advanceTick() or"
                        + " advanceTicks(n), not by seconds");
        assertThatThrownBy(seconds::advanceTick)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("this VM's clock counts seconds");
        assertThatThrownBy(() -> seconds.advanceTicks(2))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("this VM's clock counts seconds");
        assertThatThrownBy(() -> ticking.advanceTicks(-1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("count must not be negative, not -1");
        assertThat(ticking.ticks()).isZero();
        assertThat(seconds.ticks()).isZero();
    }

    @Test
    void ticksCountTheClock() {
        var vm = Engine.builder().ticksPerSecond(RATE).build().newVm(printed::add);

        vm.advanceTick();
        vm.advanceTicks(0);
        vm.advanceTicks(41);

        assertThat(vm.ticks()).isEqualTo(42);
        var seconds = Engine.builder().build().newVm(printed::add);
        seconds.advance(0.5f);
        seconds.advance(0);
        assertThat(seconds.ticks()).isEqualTo(2);
    }

    @Test
    void waitsEndOnTheTicksTheirRoundingGives() {
        var vm = loaded(Engine.builder().ticksPerSecond(RATE).build());

        runCounting(vm, 1000);

        assertThat(printed).containsExactly("one 1", "next 1", "tenth 6", "half 30", "long 1000");
    }

    @Test
    void aTrapEndsACallOfManyTicksAfterItsTick() {
        var vm = Engine.builder().ticksPerSecond(RATE).build().newVm(printed::add);
        vm.load(Source.of("m.script", """
                coroutine fn failing() {
                    wait 3 ticks;
                    let items: List<i32> = [];
                    print(items[0]);
                }
                coroutine fn later() {
                    wait 5 ticks;
                    print("later");
                }
                start failing();
                start later();
                """));

        assertThatThrownBy(() -> vm.advanceTicks(10)).isInstanceOf(ScriptTrap.class);

        assertThat(vm.ticks()).isEqualTo(3);
        vm.advanceTicks(2);
        assertThat(printed).containsExactly("later");
        VmInvariants.check(vm);
    }

    @Test
    void twoVmsTickedAlikeResumeAlike() {
        var engine = Engine.builder().ticksPerSecond(RATE).build();
        var stepped = new ArrayList<String>();
        var first = engine.newVm(stepped::add);
        first.load(Source.of("m.script", TIMED));
        for (var tick = 0; tick < 1000; tick++) {
            first.call("m", "count");
            first.advanceTick();
        }
        var second = loaded(engine);

        runCounting(second, 1000);

        assertThat(printed).isEqualTo(stepped).hasSize(5);
    }

    @Test
    void aRestoredVmGoesOnTickForTick() {
        var engine = Engine.builder().ticksPerSecond(RATE).build();
        var original = engine.newVm(printed::add);
        var modules = List.of(original.load(Source.of("m.script", TIMED)));
        runCounting(original, 10);
        var save = original.save();
        var restoredOutput = new ArrayList<String>();
        var restored = engine.newVm(restoredOutput::add);

        assertThat(restored.restore(SavedVm.parse(save), modules)).isEmpty();

        assertThat(restored.ticks()).isEqualTo(10);
        assertThat(restored.save()).isEqualTo(save);
        printed.clear();
        runCounting(original, 990);
        runCounting(restored, 990);
        assertThat(restoredOutput).isEqualTo(printed).containsExactly("half 30", "long 1000");
        assertThat(restored.save()).isEqualTo(original.save());
    }

    @Test
    void aRollbackPutsTheClockBack() {
        var vm = loaded(Engine.builder().ticksPerSecond(RATE).build());
        vm.advanceTicks(3);
        var before = vm.save();

        assertThatThrownBy(() -> vm.transaction(() -> {
                    vm.advanceTicks(40);
                    throw new IllegalStateException("rolled back");
                }))
                .hasMessage("rolled back");

        assertThat(vm.ticks()).isEqualTo(3);
        assertThat(vm.save()).isEqualTo(before);
        VmInvariants.check(vm);
    }

    @Test
    void aSaveRestoresOnlyIntoAnEngineWithTheSameClock() {
        var ticking = Engine.builder().ticksPerSecond(RATE).build().newVm(printed::add);
        ticking.advanceTicks(2);
        var tickSave = SavedVm.parse(ticking.save());
        var secondsSave =
                SavedVm.parse(Engine.builder().build().newVm(printed::add).save());

        assertThat(tickSave.ticksPerSecond()).isEqualTo(OptionalInt.of(RATE));
        assertThat(secondsSave.ticksPerSecond()).isEqualTo(OptionalInt.empty());

        assertThatThrownBy(() -> Engine.builder().build().newVm(printed::add).restore(tickSave, List.of()))
                .isInstanceOf(InvalidSaveException.class)
                .hasMessageContaining(
                        "the save holds a clock of 60 ticks per second, but this engine's clock" + " counts seconds");
        assertThatThrownBy(() -> Engine.builder()
                        .ticksPerSecond(30)
                        .build()
                        .newVm(printed::add)
                        .restore(tickSave, List.of()))
                .isInstanceOf(InvalidSaveException.class)
                .hasMessageContaining("this engine's clock counts 30 ticks per second");
        assertThatThrownBy(() -> Engine.builder()
                        .ticksPerSecond(RATE)
                        .build()
                        .newVm(printed::add)
                        .restore(secondsSave, List.of()))
                .isInstanceOf(InvalidSaveException.class)
                .hasMessageContaining("the save holds a clock in seconds");
    }

    private Vm loaded(Engine engine) {
        var vm = engine.newVm(printed::add);
        vm.load(Source.of("m.script", TIMED));
        return vm;
    }

    /// Runs `count` ticks of `vm`, counting each in the module's `tick` before it runs.
    private static void runCounting(Vm vm, int count) {
        for (var tick = 0; tick < count; tick++) {
            vm.call("m", "count");
            vm.advanceTicks(1);
        }
    }
}
