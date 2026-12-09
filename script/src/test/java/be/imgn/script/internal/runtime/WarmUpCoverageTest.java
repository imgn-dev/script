package be.imgn.script.internal.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/// The warm-up initialises every class a support method can initialise, whatever its arguments, and every class the
/// paths between script code and the host initialise (design 4, milestone 2 design 10.2): a class a script initialises
/// first near the end of the stack can be left unusable for the whole process. The test JVM's classes are already
/// initialised, so the check runs in a fresh JVM: [ClassInitialisationProbe], which also fails if a path did not run
/// as it should.
class WarmUpCoverageTest {

    @Test
    void noPathInitialisesAClassAfterTheWarmUp() throws IOException, InterruptedException, URISyntaxException {
        var java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        var process = new ProcessBuilder(
                        java,
                        "-Xlog:class+init=info:stdout",
                        "-cp",
                        classPath(),
                        ClassInitialisationProbe.class.getName())
                .redirectErrorStream(true)
                .start();
        var output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);

        assertThat(process.waitFor()).as(output).isZero();
        var lines = output.lines().toList();
        var start = indexOfInitialisation(lines, ClassInitialisationProbe.Start.class);
        var end = indexOfInitialisation(lines, ClassInitialisationProbe.End.class);
        assertThat(start).as(output).isNotNegative();
        assertThat(end).as(output).isGreaterThan(start);
        assertThat(lines.subList(start + 1, end))
                .filteredOn(line -> line.contains("Initializing '"))
                .isEmpty();
    }

    private static int indexOfInitialisation(List<String> lines, Class<?> type) {
        var logged = "Initializing '" + type.getName().replace('.', '/') + "'";
        for (var index = 0; index < lines.size(); index++) {
            if (lines.get(index).contains(logged)) {
                return index;
            }
        }
        return -1;
    }

    /// Everything the test JVM has, on the class path of the child, which runs it all in the unnamed module.
    private static String classPath() throws URISyntaxException {
        var entries = new ArrayList<String>();
        for (var property : List.of("jdk.module.path", "java.class.path")) {
            var value = System.getProperty(property);
            if (value != null && !value.isEmpty()) {
                entries.add(value);
            }
        }
        entries.add(Path.of(ClassInitialisationProbe.class
                        .getProtectionDomain()
                        .getCodeSource()
                        .getLocation()
                        .toURI())
                .toString());
        return String.join(File.pathSeparator, entries);
    }
}
