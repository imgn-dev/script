package be.imgn.script.examples.particles;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import be.imgn.script.CompilationException;
import be.imgn.script.Source;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.Test;

/// Runs the particles example, so that it cannot silently stop working as the library changes, and checks what its
/// host array gives scripts.
///
/// The expected story is `transcript.txt`, next to this class. After an intended change to the example, regenerate it
/// by running [ParticlesExample#main(String\[\])].
class ParticlesExampleTest {

    @Test
    void theExampleTellsTheExpectedStory() throws IOException {
        var expected = readLines("transcript.txt");

        assertThat(story()).isEqualTo(expected);
    }

    /// The host array is the host's: scripts change its elements in place, but cannot replace it.
    @Test
    void aScriptCannotAssignTheHostArray() {
        var script = """
                fn reset() {
                    particles = particles;
                }
                """;

        assertThat(errors(script))
                .containsExactly(
                        "E0286: 'particles' is a host array: its elements can be changed, but not the array itself");
    }

    private static List<String> story() {
        var output = new ByteArrayOutputStream();
        ParticlesExample.run(new PrintStream(output, true, UTF_8));
        return output.toString(UTF_8).lines().toList();
    }

    private static List<String> errors(String script) {
        var vm = ParticlesExample.newEngine().newVm(_ -> {});
        var exception =
                catchThrowableOfType(CompilationException.class, () -> vm.load(Source.of("cheat.script", script)));
        return exception.diagnostics().stream()
                .map(diagnostic -> diagnostic.code() + ": " + diagnostic.message())
                .toList();
    }

    private static List<String> readLines(String resourceName) throws IOException {
        try (var input = Objects.requireNonNull(ParticlesExampleTest.class.getResourceAsStream(resourceName))) {
            return new String(input.readAllBytes(), UTF_8).lines().toList();
        }
    }
}
