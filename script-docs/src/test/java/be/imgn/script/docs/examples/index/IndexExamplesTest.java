package be.imgn.script.docs.examples.index;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Engine;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;
import javax.tools.ToolProvider;
import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class IndexExamplesTest {

    @TempDir
    Path classes;

    @Test
    void theFirstHostPrintsBothGreetings() throws IOException {
        var printed = FirstHost.run(Path.of("src/test/resources/be/imgn/script/docs/examples/index"));

        assertThat(printed).containsExactly("Hello, world!", "Hello, Oksana!");
    }

    // The module requires the script module, exports the package of the class it declares, and compiles with every
    // lint on, as a project built with the parent POM would.
    @Test
    void theModuleCompilesAgainstTheScriptModule() throws IOException, URISyntaxException {
        var sources = new ArrayList<String>();
        try (Stream<Path> files = Files.walk(Path.of("src/test/resources/modules/index/game"))) {
            files.filter(file -> file.toString().endsWith(".java")).forEach(file -> sources.add(file.toString()));
        }
        var arguments = new ArrayList<String>();
        arguments.addAll(List.of(
                "--module-path",
                location(Engine.class) + File.pathSeparator + location(NullMarked.class),
                "-d",
                classes.toString(),
                "-Xlint:all",
                "-Werror",
                "-proc:none"));
        arguments.addAll(sources);
        var diagnostics = new ByteArrayOutputStream();
        var compiler = Objects.requireNonNull(ToolProvider.getSystemJavaCompiler(), "a JDK's compiler");

        var status =
                compiler.run(null, null, new PrintStream(diagnostics, true, UTF_8), arguments.toArray(String[]::new));

        assertThat(diagnostics.toString(UTF_8)).isEmpty();
        assertThat(status).isZero();
    }

    private static String location(Class<?> type) throws URISyntaxException {
        var source = Objects.requireNonNull(type.getProtectionDomain().getCodeSource(), type.getName());
        return Path.of(source.getLocation().toURI()).toString();
    }
}
