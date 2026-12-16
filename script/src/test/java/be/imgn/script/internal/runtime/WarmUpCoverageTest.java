package be.imgn.script.internal.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/// The warm-up initialises every class a support method can initialise, whatever its arguments, and every class the
/// paths between script code and the host initialise (design 4, milestone 2 design 10.2): a class a script initialises
/// first near the end of the stack can be left unusable for the whole process. The test JVM's classes are already
/// initialised, so the check runs in a fresh JVM: [ClassInitialisationProbe], which also fails if a path did not run
/// as it should.
class WarmUpCoverageTest {

    /// The paths between scripts and the host that milestone 4 design 10.4 lists, each of which the warm-up runs and
    /// [ClassInitialisationProbe] runs again deep in a recursion, marked in both by a comment `// warm-up: <path>`.
    private static final List<String> MILESTONE_4_PATHS = List.of(
            "struct-return",
            "struct-method",
            "operator",
            "match-tag",
            "match-int",
            "match-string",
            "match-float",
            "match-java-type",
            "match-java-enum",
            "mapped-call-result",
            "vector-math",
            "parse",
            "index-of",
            "struct-module-variable",
            "record-from-java",
            "record-to-java",
            "nullable-record",
            "record-host-function",
            "bridge-function",
            "bridge-call",
            "record-snippet",
            "struct-global");

    /// The paths of milestone 5 design 8.7 built so far, marked as those of milestone 4 are: `recount`, the recount a
    /// host entry runs after a trap marked the counts dirty.
    private static final List<String> MILESTONE_5_PATHS = List.of(
            "recount",
            "collection-literal",
            "element-access",
            "collection-change",
            "copy-on-write",
            "protected-argument",
            "nested-release",
            "collection-module-variable",
            "trap-with-counted-locals",
            "collection-in-compound",
            "collection-option",
            "snapshot-loop",
            "for-var",
            "live-loop",
            "loan",
            "pinned-store-copy",
            "trap-in-for-var",
            "list-removal",
            "map-lookup",
            "map-insertion",
            "map-removal",
            "map-iteration",
            "map-nesting",
            "collection-equality",
            "collection-text",
            "host-array");

    /// The paths of milestone 6 built so far (plan, "Warm-up"), marked as those of milestone 4 are.
    private static final List<String> MILESTONE_6_PATHS = List.of(
            "function-value-call",
            "function-constant",
            "function-value-store",
            "lambda-create",
            "capture-read",
            "lambda-release",
            "trap-in-lambda",
            "direct-lambda",
            "scoped-call",
            "scoped-copy",
            "trap-in-scoped-lambda",
            "search-called",
            "remove-where",
            "sort-elements",
            "sort-by",
            "trap-in-remove-where",
            "java-conversion",
            "proxy-call",
            "function-unavailable",
            "cross-module-call",
            "imported-variable",
            "imported-function-value",
            "path-value-call",
            "replaced-host-function",
            "event-handler",
            "event-raise",
            "event-record-raise",
            "handler-trap",
            "trap-listener",
            "listener-throw",
            "host-raise",
            "subscribe",
            "cancel",
            "dispatch-skips-cancelled");

    /// The paths of a metered engine (milestone 8 plan, step 1), which only its warm-up runs, marked as those of
    /// milestone 4 are.
    private static final List<String> METERED_PATHS = List.of(
            "metered-entry",
            "metered-branch",
            "metered-loop",
            "metered-collection-loop",
            "metered-map-loop",
            "metered-helper-loop",
            "metered-runtime-work",
            "metered-size",
            "metered-whole-store",
            "budget-trap",
            "depth-trap",
            "size-trap");

    /// The paths of a timed engine (milestone 9 plan, step 2), which only its warm-up runs, marked as those of
    /// milestone 4 are.
    private static final List<String> TIMED_PATHS =
            List.of("timed-entry", "timed-trap", "timed-raise", "timed-switch", "timed-callback");

    /// The argument that makes [ClassInitialisationProbe] build a metered engine.
    private static final String METERED = "metered";

    private static final String SOURCE_ROOT_PROPERTY = "script.source.root";

    /// An unmetered, untimed engine runs neither the metered nor the timed warm-up: a host that never meters or times
    /// pays nothing for them.
    @Test
    void noPathInitialisesAClassAfterTheWarmUp() throws IOException, InterruptedException, URISyntaxException {
        var lines = probeInitialisations("unmetered");

        assertThat(indexOfInitialisation(lines, MeteredWarmUp.class)).isNegative();
        assertThat(indexOfInitialisation(lines, TimedWarmUp.class)).isNegative();
        assertThat(indexOfInitialisation(lines, Timer.class)).isNegative();
    }

    /// A metered engine runs the metered warm-up too, after which no metered path initialises a class.
    @Test
    void noMeteredPathInitialisesAClassAfterTheWarmUp() throws IOException, InterruptedException, URISyntaxException {
        var lines = probeInitialisations(METERED);

        assertThat(indexOfInitialisation(lines, MeteredWarmUp.class)).isNotNegative();
    }

    /// A timed engine runs the timed warm-up too, after which no path, each through the timing layer, initialises a
    /// class.
    @Test
    void noTimedPathInitialisesAClassAfterTheWarmUp() throws IOException, InterruptedException, URISyntaxException {
        var lines = probeInitialisations("timed");

        assertThat(indexOfInitialisation(lines, TimedWarmUp.class)).isNotNegative();
    }

    /// Runs [ClassInitialisationProbe] with `mode` in a fresh JVM, checks that no class was initialised between its
    /// start and its end, and returns the lines of its log.
    private static List<String> probeInitialisations(String mode)
            throws IOException, InterruptedException, URISyntaxException {
        var java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        var process = new ProcessBuilder(
                        java,
                        "-Xlog:class+init=info:stdout",
                        "-cp",
                        classPath(),
                        ClassInitialisationProbe.class.getName(),
                        mode)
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
        return lines;
    }

    /// Each path of milestone 4 design 10.4 is marked in the warm-up's sources and in the probe's, so that a path
    /// left out of either fails here rather than going unchecked.
    @Test
    void everyPathOfTheDesignIsWarmedUpAndProbed() throws IOException {
        var root = Path.of(Objects.requireNonNull(
                System.getProperty(SOURCE_ROOT_PROPERTY), SOURCE_ROOT_PROPERTY + " is set by script/pom.xml"));
        var warmUp = Files.readString(root.resolve(sourcePath("main", RuntimeWarmUp.class)));
        var probe = Files.readString(root.resolve(sourcePath("test", ClassInitialisationProbe.class)));

        for (var path : Stream.of(MILESTONE_4_PATHS, MILESTONE_5_PATHS, MILESTONE_6_PATHS, METERED_PATHS, TIMED_PATHS)
                .flatMap(List::stream)
                .toList()) {
            var marker = "(?m)^\\s*// warm-up: " + Pattern.quote(path) + "\\s*$";
            assertThat(warmUp).as("RuntimeWarmUp marks %s", path).containsPattern(marker);
            assertThat(probe).as("ClassInitialisationProbe marks %s", path).containsPattern(marker);
        }
    }

    /// Returns the path of the source file of the top-level class `type` under the source set `sourceSet`.
    private static Path sourcePath(String sourceSet, Class<?> type) {
        return Path.of(sourceSet, "java", type.getName().replace('.', File.separatorChar) + ".java");
    }

    /// The warm-up declares classes whose nullness it must not take from JSpecify's annotations: a host may run
    /// the library without them, which it requires statically only, and the warm-up's modules must compile all
    /// the same.
    @Test
    void theWarmUpRunsWithoutJSpecify() throws IOException, InterruptedException, URISyntaxException {
        var java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        var classPath = locationOf(BareClassPathProbe.class) + File.pathSeparator + locationOf(RuntimeWarmUp.class);
        var process = new ProcessBuilder(java, "-cp", classPath, BareClassPathProbe.class.getName())
                .redirectErrorStream(true)
                .start();
        var output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);

        assertThat(process.waitFor()).as(output).isZero();
    }

    private static String locationOf(Class<?> type) throws URISyntaxException {
        return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI())
                .toString();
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
