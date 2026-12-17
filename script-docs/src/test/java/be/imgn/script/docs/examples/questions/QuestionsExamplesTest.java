package be.imgn.script.docs.examples.questions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.Engine;
import be.imgn.script.SavedVm;
import be.imgn.script.ScriptTrap;
import be.imgn.script.Source;
import be.imgn.script.TrapKind;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.Test;

class QuestionsExamplesTest {

    private final Engine engine = Engine.create();
    private final List<Source> scripts = List.of(Source.of("dice.script", script("dice.script")));

    @Test
    void theSameSeedGivesTheSameGame() {
        var first = Replay.start(engine, scripts, 1_234);
        var second = Replay.start(engine, scripts, 1_234);
        var other = Replay.start(engine, scripts, 4_321);

        var rolls = Replay.rolls(first, 20);

        assertThat(Replay.rolls(second, 20)).isEqualTo(rolls);
        assertThat(Replay.rolls(other, 20)).isNotEqualTo(rolls);
    }

    @Test
    void aRestoredGameRollsAsTheSavedOneWould() {
        var vm = Replay.start(engine, scripts, 1_234);
        var saved = vm.save();
        var restored = engine.newVm(line -> {});
        restored.restore(SavedVm.parse(saved), engine.compileAll(scripts, restored.definitions()));

        assertThat(Replay.rolls(restored, 20)).isEqualTo(Replay.rolls(vm, 20));
    }

    @Test
    void roomsShareTheCompiledScriptsNotTheirState() {
        var rooms = Rooms.open(engine, scripts, 3);
        rooms.get(0).random().seed(7);
        rooms.get(1).random().seed(7);
        rooms.get(2).random().seed(8);

        var rolls = Replay.rolls(rooms.get(0), 20);

        assertThat(Replay.rolls(rooms.get(1), 20)).isEqualTo(rolls);
        assertThat(Replay.rolls(rooms.get(2), 20)).isNotEqualTo(rolls);
        assertThat(rooms.get(2).inspect().modules())
                .singleElement()
                .extracting(m -> m.name())
                .isEqualTo("dice");
    }

    @Test
    void aRunawayRecursionTrapsWithoutMeteringAndTheVmGoesOn() {
        var vm = engine.newVm(line -> {});
        vm.load(Source.of(
                "echo.script",
                "export fn echo(n: i32) -> i32 { return echo(n + 1) + 1; } export fn ok() -> i32 { return 1; }"));

        assertThatThrownBy(() -> vm.call("echo", "echo", 0))
                .isInstanceOfSatisfying(
                        ScriptTrap.class, trap -> assertThat(trap.kind()).isEqualTo(TrapKind.CALL_DEPTH_EXCEEDED));
        assertThat(vm.call("echo", "ok")).isEqualTo(1);
    }

    static String script(String name) {
        try (var in = Objects.requireNonNull(QuestionsExamplesTest.class.getResourceAsStream(name), name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
