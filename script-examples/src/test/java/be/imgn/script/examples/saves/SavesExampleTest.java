package be.imgn.script.examples.saves;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.Migration;
import be.imgn.script.Mismatch;
import be.imgn.script.StateMismatchException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.Test;

/// Runs the saves example, so that it cannot silently stop working as the library changes, and checks what its
/// story shows: a game saved after any turn and restored goes on as the uninterrupted game; the patched module
/// takes the saved state; the hot reload runs the new handler and keeps the state and the subscriptions.
///
/// The expected story is `transcript.txt`, next to this class. After an intended change to the example, regenerate
/// it by running [SavesExample#main(String\[\])].
class SavesExampleTest {

    @Test
    void theExampleTellsTheExpectedStory() throws IOException {
        var expected = readLines("transcript.txt");

        var output = new ByteArrayOutputStream();
        SavesExample.run(new PrintStream(output, true, UTF_8));

        assertThat(output.toString(UTF_8).lines().toList()).isEqualTo(expected);
    }

    @Test
    void aGameSavedAfterAnyTurnAndRestoredGoesOnAsTheUninterruptedGame() {
        var uninterruptedOutput = new ByteArrayOutputStream();
        var uninterrupted = new SavesExample(new PrintStream(uninterruptedOutput, true, UTF_8));
        var expectedGame = uninterrupted.newGame();
        uninterrupted.playTurns(expectedGame, 1, SavesExample.TURNS);
        var expectedSave = expectedGame.save();

        for (var savedTurn = 0; savedTurn <= SavesExample.TURNS; savedTurn++) {
            var output = new ByteArrayOutputStream();
            var example = new SavesExample(new PrintStream(output, true, UTF_8));
            var game = example.newGame();
            example.playTurns(game, 1, savedTurn);
            var restored = example.newVm();
            var resolved = example.restore(restored, game.save(), SavesExample.PARTY, Migration.DEFAULT);
            example.playTurns(restored, savedTurn + 1, SavesExample.TURNS);

            assertThat(resolved).as("saved after turn %d", savedTurn).isEmpty();
            assertThat(output.toString(UTF_8))
                    .as("saved after turn %d", savedTurn)
                    .isEqualTo(uninterruptedOutput.toString(UTF_8));
            assertThat(restored.save()).as("saved after turn %d", savedTurn).isEqualTo(expectedSave);
        }
    }

    @Test
    void thePatchedModuleTakesTheSavedInventoryUnderItsNewName() {
        var output = new ByteArrayOutputStream();
        var example = new SavesExample(new PrintStream(output, true, UTF_8));
        var game = example.newGame();
        example.playTurns(game, 1, SavesExample.TURNS);
        var save = game.save();
        example.report(game);
        var inventory = lastLineStartingWith(output, "  Inventory: ");

        assertThatThrownBy(() -> example.restore(example.newVm(), save, SavesExample.PATCHED_PARTY, Migration.DEFAULT))
                .isInstanceOf(StateMismatchException.class)
                .hasMessageContaining("module 'party': variable 'inventory' of type 'Map<string, i32>' is not in the"
                        + " current code");
        var patched = example.newVm();
        var resolved = example.restore(patched, save, SavesExample.PATCHED_PARTY, SavesExample.RENAME_INVENTORY);
        example.report(patched);

        assertThat(resolved).containsExactly(new Mismatch.VariableMissing("party", "inventory", "Map<string, i32>"));
        assertThat(lastLineStartingWith(output, "  Backpack: "))
                .isEqualTo(inventory.replace("  Inventory: ", "  Backpack: "));
        assertThat(lastLineStartingWith(output, "  Aria: ")).contains(", 0 xp, ");
    }

    @Test
    void theHotReloadRunsTheNewHandlerAndKeepsTheStateAndTheHunts() {
        var output = new ByteArrayOutputStream();
        var example = new SavesExample(new PrintStream(output, true, UTF_8));
        var game = example.newGame();
        example.playTurns(game, 1, SavesExample.TURNS + 1);
        output.reset();
        example.report(game);
        var before = output.toString(UTF_8);
        output.reset();

        var reported = example.reloadQuests(game);
        example.report(game);
        var after = output.toString(UTF_8);
        output.reset();
        example.playTurns(game, SavesExample.TURNS + 2, SavesExample.TURNS + 2);

        assertThat(reported).isEmpty();
        assertThat(after).isEqualTo(before);
        assertThat(output.toString(UTF_8).lines().toList())
                .contains("  The guild pays 5 gold for the cave troll.", "  Quest done: the troll hunt pays 100 gold.");
    }

    private static String lastLineStartingWith(ByteArrayOutputStream output, String prefix) {
        return output.toString(UTF_8)
                .lines()
                .filter(line -> line.startsWith(prefix))
                .reduce((first, second) -> second)
                .orElseThrow();
    }

    private static List<String> readLines(String resourceName) throws IOException {
        try (var input = Objects.requireNonNull(SavesExampleTest.class.getResourceAsStream(resourceName))) {
            return new String(input.readAllBytes(), UTF_8).lines().toList();
        }
    }
}
