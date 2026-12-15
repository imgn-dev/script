package be.imgn.script.internal.runtime;

import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.ResourceLimits;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The counted call depth keeps every call path off the end of the stack (milestone 8 design 5, CD1, CD2): in child
/// JVMs with explicit stacks of 512 KB and 1 MB, interpreted (`-Xint`, the largest frames) and compiled,
/// [DepthStackProbe] measures each path's bytes per level on the platform the build runs on, and the units a
/// metered VM charges per level, then recurses through every path with frames of 1 and of 60 locals: on 1 MB under
/// the default call depth, on 512 KB under CD1's 2,457 units. Each path must be charged at least 1.25 times its
/// bytes per level, the stack below the first script frame must be under 128 KB, and every recursion must end in
/// the counted trap, never the fallback. The measurements are logged, which the test report keeps.
class CallDepthStackTest {

    private static final System.Logger LOGGER = System.getLogger(CallDepthStackTest.class.getName());

    private static final int KILOBYTE = 1024;

    /// The stack sizes the probes run with, in kilobytes.
    private static final int SMALL_STACK = 512;

    private static final int LARGE_STACK = 1024;

    /// CD1's call depth for a stack of 512 KB: `(512 KB − 128 KB) / 128 / 1.25`.
    private static final int SMALL_STACK_DEPTH = 2457;

    /// The bytes of a unit of depth, the margin each path's charge must keep over its bytes, and the most the stack
    /// below the first script frame may take (design CD1).
    private static final int UNIT_BYTES = 128;

    private static final double MARGIN = 1.25;

    private static final int RESERVED_BYTES = 128 * KILOBYTE;

    @Test
    void everyPathIsChargedItsStackAndEndsInTheCountedTrap(@TempDir Path directory)
            throws IOException, InterruptedException, URISyntaxException {
        var defaultDepth = ResourceLimits.DEFAULT.callDepth();
        var probes = List.of(
                new Probe(true, SMALL_STACK, true, SMALL_STACK_DEPTH),
                new Probe(true, LARGE_STACK, true, defaultDepth),
                new Probe(false, SMALL_STACK, false, SMALL_STACK_DEPTH),
                new Probe(false, LARGE_STACK, false, defaultDepth));
        var results = run(probes, directory);
        var small = results.get(0);
        var large = results.get(1);
        var problems = new ArrayList<String>();
        var report = new StringBuilder();
        for (var key : large.keySet()) {
            var atSmall = requireNonNull(small.get(key), key);
            var atLarge = requireNonNull(large.get(key), key);
            var bytesPerLevel = (LARGE_STACK - SMALL_STACK) * KILOBYTE / (double) (atLarge.levels() - atSmall.levels());
            var charged = atSmall.units() * UNIT_BYTES;
            var below = LARGE_STACK * KILOBYTE - atLarge.levels() * bytesPerLevel;
            report.append(String.format(
                    "%s: %d and %d levels, %.0f bytes per level, charged %.0f (%.2f times), %.0f KB below%n",
                    key,
                    atSmall.levels(),
                    atLarge.levels(),
                    bytesPerLevel,
                    charged,
                    charged / bytesPerLevel,
                    below / KILOBYTE));
            if (charged < MARGIN * bytesPerLevel) {
                problems.add(key + " is charged " + charged + " bytes per level, under " + MARGIN + " times its "
                        + bytesPerLevel);
            }
            if (below >= RESERVED_BYTES) {
                problems.add(key + " leaves " + below + " bytes below its first script frame");
            }
        }
        for (var index = 0; index < probes.size(); index++) {
            var probe = probes.get(index);
            results.get(index).forEach((key, line) -> {
                if (!line.outcome().equals("counted")) {
                    problems.add(key + " ended " + line.outcome() + " (" + probe.name() + ")");
                }
            });
        }
        LOGGER.log(System.Logger.Level.INFO, report);

        assertThat(problems).as("%s", report).isEmpty();
    }

    /// Runs `probes` at once, each in a JVM of its own writing to a file of `directory`, and returns what each
    /// wrote, in order, by path and frame.
    private static List<Map<String, Line>> run(List<Probe> probes, Path directory)
            throws IOException, InterruptedException, URISyntaxException {
        var processes = new ArrayList<Process>();
        var outputs = new ArrayList<Path>();
        for (var index = 0; index < probes.size(); index++) {
            var probe = probes.get(index);
            var output = directory.resolve("probe" + index + ".txt");
            outputs.add(output);
            processes.add(ChildJvm.start(
                    probe.options(),
                    DepthStackProbe.class,
                    List.of(output.toString(), probe.measures() ? "measure" : "check", "" + probe.callDepth())));
        }
        var results = new ArrayList<Map<String, Line>>();
        for (var index = 0; index < probes.size(); index++) {
            assertThat(processes.get(index).waitFor())
                    .as("the probe %s", probes.get(index).name())
                    .isZero();
            var lines = new LinkedHashMap<String, Line>();
            for (var text : Files.readAllLines(outputs.get(index))) {
                var parts = text.split(" ", -1);
                var line = new Line(
                        parts[0],
                        Integer.parseInt(parts[1]),
                        Integer.parseInt(parts[2]),
                        Double.parseDouble(parts[3]),
                        parts[4]);
                lines.put(line.path() + " with " + line.locals() + " locals", line);
            }
            results.add(lines);
        }
        return results;
    }

    /// One probe: interpreted or compiled, its stack, whether it measures, and the call depth of its recursions.
    private record Probe(boolean interpreted, int stackKilobytes, boolean measures, int callDepth) {

        List<String> options() {
            var options = new ArrayList<String>();
            if (interpreted) {
                options.add("-Xint");
            }
            options.add("-Xss" + stackKilobytes + "k");
            return options;
        }

        String name() {
            return (interpreted ? "interpreted" : "compiled") + ", " + stackKilobytes + " KB";
        }
    }

    /// What a probe wrote for one path and frame.
    private record Line(String path, int locals, int levels, double units, String outcome) {}
}
