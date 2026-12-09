package be.imgn.script.internal.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/// A stack overflow deep in script code must not leave any class half-initialised (design 4). The test JVM's classes
/// are already initialised, so the check runs in a fresh JVM: [OverflowProbe].
class StackOverflowRecoveryTest {

    @Test
    void anOverflowAtTheEdgeOfTheStackLeavesTheRuntimeUsable()
            throws IOException, InterruptedException, URISyntaxException {
        var java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        // Interpreted only, so that frames keep their size and the edge of the stack stays where the probe found it.
        var process = new ProcessBuilder(java, "-Xint", "-cp", classPath(), OverflowProbe.class.getName())
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .start();

        assertThat(process.waitFor()).isEqualTo(OverflowProbe.SUCCESS);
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
        entries.add(Path.of(OverflowProbe.class
                        .getProtectionDomain()
                        .getCodeSource()
                        .getLocation()
                        .toURI())
                .toString());
        return String.join(File.pathSeparator, entries);
    }
}
