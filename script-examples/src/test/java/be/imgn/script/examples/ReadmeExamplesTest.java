package be.imgn.script.examples;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Runs the Java examples of the root `README.md` as they are written there, so that they cannot silently stop
/// working as the library changes: each fenced `java` block is compiled at test time as the body of a method, in a
/// class whose nested `System` stands for `java.lang.System`, so that what the example prints is captured without
/// changing a character of it, and what it prints is checked.
class ReadmeExamplesTest {

    /// A fenced `java` block of the README.
    private static final Pattern JAVA_BLOCK = Pattern.compile("(?s)```java\n(.*?)```");

    /// What the second example needs from the first: a VM printing to the standard output.
    private static final String VM_PREAMBLE = """
            var engine = Engine.create();
            var vm = engine.newVm(System.out::println);
            """;

    @TempDir
    Path classes;

    @Test
    void theEmbeddingExamplePrintsWhatItsCommentsSay() throws Exception {
        var printed = run("ReadmeEmbedding", javaBlocks().get(0));

        assertThat(printed).containsExactly("sold 1, 70 gold left", "true", "70");
    }

    @Test
    void theCoroutineExamplePrintsWhatItsCommentsSay() throws Exception {
        var printed = run("ReadmeCoroutines", VM_PREAMBLE + javaBlocks().get(1));

        assertThat(printed)
                .containsExactly("Where am I?", "waiting 1.0 s", "Oksana should find the village.", "Off we go.");
    }

    @Test
    void theReadmeHasTheTwoJavaExamples() throws IOException {
        assertThat(javaBlocks()).hasSize(2);
    }

    /// Returns the fenced `java` blocks of the README, in order.
    private static List<String> javaBlocks() throws IOException {
        var readme = Files.readString(Path.of("").toAbsolutePath().resolveSibling("README.md"), UTF_8);
        var blocks = new ArrayList<String>();
        var matcher = JAVA_BLOCK.matcher(readme);
        while (matcher.find()) {
            blocks.add(matcher.group(1));
        }
        return blocks;
    }

    /// Compiles `body` as the body of the method `run` of the class `name`, runs it, and returns the lines it
    /// printed.
    private List<String> run(String name, String body) throws Exception {
        var source = classes.resolve(name + ".java");
        Files.writeString(source, """
                import be.imgn.script.*;
                import java.util.function.*;

                public final class %s {

                    public static final class System {
                        public static java.io.PrintStream out;
                    }

                    public static void run() throws Exception {
                %s
                    }
                }
                """.formatted(name, body), UTF_8);
        var classPath = Objects.requireNonNullElse(
                System.getProperty("surefire.test.class.path"), System.getProperty("java.class.path"));
        var diagnostics = new ByteArrayOutputStream();
        var compiler = Objects.requireNonNull(ToolProvider.getSystemJavaCompiler(), "a JDK's compiler");
        var status = compiler.run(
                null,
                null,
                diagnostics,
                "-classpath",
                classPath,
                "-d",
                classes.toString(),
                "-Xlint:none",
                "-XDrawDiagnostics",
                "-Xmaxerrs",
                "20",
                "-proc:none",
                source.toString());
        assertThat(status)
                .as("the compilation of the README's example %s: %s", name, diagnostics.toString(UTF_8))
                .isZero();

        var output = new ByteArrayOutputStream();
        try (var loader =
                new URLClassLoader(new URL[] {classes.toUri().toURL()}, ReadmeExamplesTest.class.getClassLoader())) {
            var example = loader.loadClass(name);
            var system = loader.loadClass(name + "$System");
            system.getField("out").set(null, new PrintStream(output, true, UTF_8));
            example.getMethod("run").invoke(null);
        }
        return output.toString(UTF_8).lines().toList();
    }
}
