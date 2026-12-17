package be.imgn.script.internal.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Script classes are debuggable with a Java debugger (milestone 9 design 7): the probe, `DebuggerProbe.java` in
/// `src/test/debugger`, run by the JDK's source launcher, debugs [DebugTarget] through JDI and prints what it saw.
/// The probe launches the debuggee on a port of JDI's choice; the test waits for it with a generous bound and always
/// destroys it and the debuggee, and its failure message holds the probe's whole output.
class DebuggerTest {

    private static final Duration TIMEOUT = Duration.ofMinutes(2);

    /// What the probe sees, in order: a breakpoint by line in a module's class, with its parameter and locals by
    /// their source names, a struct local as one variable per scalar; a step over; a step into another module's
    /// function through its call site; the stack's script frames with their source names and lines; a breakpoint
    /// on a snippet's trailing value; and a breakpoint after a coroutine's `wait`, in its resume method, which a
    /// tick reached (milestone 10 design 8), with its parameter and locals by their source names.
    private static final List<String> EXPECTED = List.of(
            "prepared script.combat combat.script",
            "breakpoint combat.script:6 script.combat.update",
            "variable level = 3",
            "variable name = goblin",
            "variable speed = 1.5",
            "step over combat.script:7 script.combat.update",
            "variable level = 3",
            "variable name = goblin",
            "variable position$x = 2.0",
            "variable position$y = 3.0",
            "variable speed = 1.5",
            "step into lib.script:2 script.lib.bonus",
            "variable level = 3",
            "frame lib.script:2 script.lib.bonus",
            "frame combat.script:7 script.combat.update",
            "prepared script.$snippet <snippet>",
            "breakpoint <snippet>:2 script.$snippet.$snippet",
            "variable base = 4",
            "prepared script.quests quests.script",
            "breakpoint quests.script:5 script.quests.intro$$resume",
            "variable greeting = welcome",
            "variable hero = hero",
            "variable line = welcome, hero",
            "frame quests.script:5 script.quests.intro$$resume",
            "done");

    @Test
    void aJavaDebuggerStopsStepsAndReadsTheVariablesOfScriptCode(@TempDir Path directory) throws Exception {
        var output = directory.resolve("probe.txt");
        var probe = new ProcessBuilder(
                        Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                        probeSource().toString(),
                        ChildJvm.classPath(DebugTarget.class),
                        DebugTarget.class.getName())
                .redirectErrorStream(true)
                .redirectOutput(output.toFile())
                .start();
        boolean exited;
        try {
            exited = probe.waitFor(TIMEOUT.toSeconds(), TimeUnit.SECONDS);
        } finally {
            probe.descendants().forEach(ProcessHandle::destroyForcibly);
            probe.destroyForcibly();
        }
        var lines = Files.readAllLines(output);

        assertThat(exited)
                .as("the probe should end within %s; its output:%n%s", TIMEOUT, String.join("\n", lines))
                .isTrue();
        assertThat(probe.exitValue())
                .as("the probe's exit status; its output:%n%s", String.join("\n", lines))
                .isZero();
        assertThat(lines.stream().filter(line -> !line.startsWith("debuggee: ")).toList())
                .as("the probe's output")
                .containsSubsequence(EXPECTED);
    }

    private static Path probeSource() {
        return Path.of(System.getProperty("script.source.root"), "test", "debugger", "DebuggerProbe.java");
    }
}
