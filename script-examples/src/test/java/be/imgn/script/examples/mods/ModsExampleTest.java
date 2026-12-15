package be.imgn.script.examples.mods;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.Test;

/// Runs the mods example, so that it cannot silently stop working as the library changes.
///
/// The expected story is `transcript.txt`, next to this class. After an intended change to the example, regenerate it
/// by running [ModsExample#main(String\[\])].
class ModsExampleTest {

    @Test
    void theExampleTellsTheExpectedStory() throws IOException {
        var expected = readLines("transcript.txt");

        assertThat(story()).isEqualTo(expected);
    }

    private static List<String> story() {
        var output = new ByteArrayOutputStream();
        ModsExample.run(new PrintStream(output, true, UTF_8));
        return output.toString(UTF_8).lines().toList();
    }

    private static List<String> readLines(String resourceName) throws IOException {
        try (var input = Objects.requireNonNull(ModsExampleTest.class.getResourceAsStream(resourceName))) {
            return new String(input.readAllBytes(), UTF_8).lines().toList();
        }
    }
}
