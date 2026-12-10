package be.imgn.script.examples.turrets;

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

/// Runs the turrets example, so that it cannot silently stop working as the library changes, and checks what its
/// declarations give scripts.
///
/// The expected story is `transcript.txt`, next to this class. After an intended change to the example, regenerate it
/// by running [TurretsExample#main(String\[\])].
class TurretsExampleTest {

    @Test
    void theExampleTellsTheExpectedStory() throws IOException {
        var expected = readLines("transcript.txt");

        assertThat(story()).isEqualTo(expected);
    }

    /// `Drone` is sealed and abstract, and the engine declares both its subclasses: an arm for each covers every drone,
    /// and a `match` without the arm for `Tank` misses it.
    @Test
    void aMatchOnADroneMustCoverEverySubclass() {
        var script = """
                fn weight(drone: Drone) -> f32 {
                    return match drone {
                        Scout _ => 1.0,
                    };
                }
                """;

        assertThat(errors(script))
                .containsExactly("E0269: this 'match' does not cover every value: missing case 'Tank _'");
    }

    /// The mapped records are the host's form of `vec3` and `quat` values: scripts write the built-in types, and the
    /// record classes are no types to them.
    @Test
    void aScriptCannotNameTheMappedRecords() {
        var script = """
                fn origin() -> vec3 {
                    return new Vector3(0.0, 0.0, 0.0);
                }
                """;

        assertThat(errors(script)).containsExactly("E0229: unknown type 'Vector3'");
    }

    private static List<String> story() {
        var output = new ByteArrayOutputStream();
        TurretsExample.run(new PrintStream(output, true, UTF_8));
        return output.toString(UTF_8).lines().toList();
    }

    private static List<String> errors(String script) {
        var vm = TurretsExample.newEngine().newVm(_ -> {});
        var exception =
                catchThrowableOfType(CompilationException.class, () -> vm.load(Source.of("cheat.script", script)));
        return exception.diagnostics().stream()
                .map(diagnostic -> diagnostic.code() + ": " + diagnostic.message())
                .toList();
    }

    private static List<String> readLines(String resourceName) throws IOException {
        try (var input = Objects.requireNonNull(TurretsExampleTest.class.getResourceAsStream(resourceName))) {
            return new String(input.readAllBytes(), UTF_8).lines().toList();
        }
    }
}
