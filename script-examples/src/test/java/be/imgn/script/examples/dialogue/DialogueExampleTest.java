package be.imgn.script.examples.dialogue;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.Test;

/// Runs the dialogue example, so that it cannot silently stop working as the library changes.
///
/// The expected story is `transcript-seed-42.txt`, next to this class. After an intended change to the example,
/// regenerate it by running [DialogueExample#main(String\[\])] without arguments.
class DialogueExampleTest {

    private static final long SEED = 42;

    @Test
    void theExampleTellsTheExpectedStory() throws IOException {
        var expected = readLines("transcript-seed-42.txt");

        assertThat(story(SEED)).isEqualTo(expected);
    }

    @Test
    void anotherSeedCanFailThePersuasionCheck() {
        // With the seed 1, Brom rolls 7, and 7 - 1 is below 12.
        assertThat(story(1))
                .contains("(Brom rolls 1d20: 7)", "Elder: A bounty is a bounty.", "The party's purse holds 30 gold.")
                .doesNotContain("Elder: You drive a hard bargain. Half as much again, then.");
    }

    @Test
    void theSameSeedTellsTheSameStory() {
        assertThat(story(SEED)).isEqualTo(story(SEED));
    }

    private static List<String> story(long seed) {
        var output = new ByteArrayOutputStream();
        DialogueExample.run(new PrintStream(output, true, UTF_8), seed);
        return output.toString(UTF_8).lines().toList();
    }

    private static List<String> readLines(String resourceName) throws IOException {
        try (var input = Objects.requireNonNull(DialogueExampleTest.class.getResourceAsStream(resourceName))) {
            return new String(input.readAllBytes(), UTF_8).lines().toList();
        }
    }
}
