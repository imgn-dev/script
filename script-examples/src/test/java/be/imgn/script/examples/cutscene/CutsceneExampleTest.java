package be.imgn.script.examples.cutscene;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.Test;

/// Runs the cutscene example, so that it cannot silently stop working as the library changes, and checks what its
/// story shows: a scene saved after any tick, its coroutines suspended wherever they are, and restored goes on as
/// the uninterrupted scene.
///
/// The expected story is `transcript.txt`, next to this class. After an intended change to the example, regenerate
/// it by running [CutsceneExample#main(String\[\])].
class CutsceneExampleTest {

    @Test
    void theExampleTellsTheExpectedStory() throws IOException {
        var expected = readLines("transcript.txt");

        var output = new ByteArrayOutputStream();
        CutsceneExample.run(new PrintStream(output, true, UTF_8));

        assertThat(output.toString(UTF_8).lines().toList()).isEqualTo(expected);
    }

    @Test
    void aSceneSavedAfterAnyTickAndRestoredGoesOnAsTheUninterruptedScene() {
        var uninterruptedOutput = new ByteArrayOutputStream();
        var uninterrupted = new CutsceneExample(new PrintStream(uninterruptedOutput, true, UTF_8));
        var expectedGame = uninterrupted.newGame();
        uninterrupted.playTicks(expectedGame, 1, CutsceneExample.TICKS);
        uninterrupted.report(expectedGame);
        var expectedSave = expectedGame.save();

        for (var savedTick = 0; savedTick <= CutsceneExample.TICKS; savedTick++) {
            var output = new ByteArrayOutputStream();
            var example = new CutsceneExample(new PrintStream(output, true, UTF_8));
            var game = example.newGame();
            example.playTicks(game, 1, savedTick);
            var restored = example.newVm();
            example.restore(restored, game.save());
            example.playTicks(restored, savedTick + 1, CutsceneExample.TICKS);
            example.report(restored);

            assertThat(output.toString(UTF_8))
                    .as("saved after tick %d", savedTick)
                    .isEqualTo(uninterruptedOutput.toString(UTF_8));
            assertThat(restored.save()).as("saved after tick %d", savedTick).isEqualTo(expectedSave);
        }
    }

    private static List<String> readLines(String resourceName) throws IOException {
        try (var input = Objects.requireNonNull(CutsceneExampleTest.class.getResourceAsStream(resourceName))) {
            return new String(input.readAllBytes(), UTF_8).lines().toList();
        }
    }
}
