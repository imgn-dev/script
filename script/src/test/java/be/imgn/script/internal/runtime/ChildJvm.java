package be.imgn.script.internal.runtime;

import java.io.File;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/// Starts the `main` of a test class in a JVM of its own, with everything the test JVM has on its class path,
/// for the tests whose checks a used JVM would spoil: [StackOverflowRecoveryTest], [CallDepthStackTest], and
/// the suite's `DeterminismTest`, which compares charges in an interpreted JVM with the test JVM's; its class path
/// is also the debuggee's of [DebuggerTest].
public final class ChildJvm {

    private ChildJvm() {}

    /// Starts the `main` of `mainClass` in a new JVM with the options `options` and the arguments `arguments`,
    /// discarding its output.
    public static Process start(List<String> options, Class<?> mainClass, List<String> arguments)
            throws IOException, URISyntaxException {
        var command = new ArrayList<String>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        command.addAll(options);
        command.add("-cp");
        command.add(classPath(mainClass));
        command.add(mainClass.getName());
        command.addAll(arguments);
        return new ProcessBuilder(command)
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .start();
    }

    /// Everything the test JVM has, and the location of `mainClass`, on the class path of the child, which runs it
    /// all in the unnamed module.
    static String classPath(Class<?> mainClass) throws URISyntaxException {
        var entries = new ArrayList<String>();
        for (var property : List.of("jdk.module.path", "java.class.path")) {
            var value = System.getProperty(property);
            if (value != null && !value.isEmpty()) {
                entries.add(value);
            }
        }
        entries.add(Path.of(mainClass
                        .getProtectionDomain()
                        .getCodeSource()
                        .getLocation()
                        .toURI())
                .toString());
        return String.join(File.pathSeparator, entries);
    }
}
