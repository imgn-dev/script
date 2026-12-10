package be.imgn.script.examples.guards;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import be.imgn.script.CompilationException;
import be.imgn.script.Diagnostic;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.Test;

/// Runs the guards example, so that it cannot silently stop working as the library changes, and checks that its
/// declarations keep what they hide from scripts.
///
/// The expected story is `transcript.txt`, next to this class. After an intended change to the example, regenerate it
/// by running [GuardsExample#main(String\[\])].
class GuardsExampleTest {

    @Test
    void theExampleTellsTheExpectedStory() throws IOException {
        var expected = readLines("transcript.txt");

        assertThat(story()).isEqualTo(expected);
    }

    @Test
    void aScriptCannotCallAHiddenMethod() {
        var script = """
                export fn cheat(guard: Guard) {
                    guard.teleport(12);
                }
                """;

        assertThat(errorCodes(script)).containsExactly("E0230");
    }

    @Test
    void aScriptCannotCallAMethodTheDeclarationDoesNotExpose() {
        var script = """
                export fn cheat() {
                    world.moveThief(0);
                }
                """;

        assertThat(errorCodes(script)).containsExactly("E0230");
    }

    @Test
    void aScriptMustHandleTheMappedException() {
        var script = """
                export fn careless(guard: Guard) {
                    guard.follow(Route.parse("2-8"));
                    Route.parse("2-8");
                }
                """;

        assertThat(errorCodes(script)).containsExactly("E0210", "E0248");
    }

    private static List<String> story() {
        var output = new ByteArrayOutputStream();
        GuardsExample.run(new PrintStream(output, true, UTF_8));
        return output.toString(UTF_8).lines().toList();
    }

    private static List<String> errorCodes(String script) {
        var vm = GuardsExample.newEngine().newVm(_ -> {});
        vm.defineReadOnlyVariable("world", ScriptType.of(World.class), new World(0));
        var exception =
                catchThrowableOfType(CompilationException.class, () -> vm.load(Source.of("cheat.script", script)));
        return exception.diagnostics().stream().map(Diagnostic::code).toList();
    }

    private static List<String> readLines(String resourceName) throws IOException {
        try (var input = Objects.requireNonNull(GuardsExampleTest.class.getResourceAsStream(resourceName))) {
            return new String(input.readAllBytes(), UTF_8).lines().toList();
        }
    }
}
