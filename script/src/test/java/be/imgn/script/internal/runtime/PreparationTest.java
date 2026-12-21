package be.imgn.script.internal.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// After `Vm.prepare()`, the first call of each kind of host path generates no class (design 5.20): an entry point
/// of primitives, of a struct's record and one converting a collection, raises of events with and without a
/// record, a snippet handle, a tick, a function whose code links calls and a module variable, and functions whose
/// first call runs a branch that reaches a type through a lookup or a runtime class first. The first call of each
/// allocates no more than the second, every instruction of generated code having been linked ahead (design
/// 5.20.4), but a first conversion of a collection's shape, which allocates at most [#CACHING_ALLOWANCE] bytes
/// more, once. The JDK
/// compiles a form of its own for what each handle calls at its 128th call, a few classes once, and none after.
/// Measured by [PreparationProbe] in a JVM of its own, whose control shows that the count sees the classes the JDK
/// generates at an unprepared first call.
class PreparationTest {

    /// What the first call of a [PreparationProbe#CACHING_KINDS] kind may allocate beyond its second.
    private static final long CACHING_ALLOWANCE = 1024;

    /// The classes the JDK may generate for what one handle calls when it customizes it, at its 128th call.
    private static final long CUSTOMIZED_CLASSES = 4;

    private static final int CLASSES = 0;
    private static final int FIRST = 1;
    private static final int SECOND = 2;
    private static final int LATER_CLASSES = 3;
    private static final int STEADY_CLASSES = 4;

    @Test
    void aPreparedFirstCallGeneratesNoClass(@TempDir Path directory)
            throws IOException, InterruptedException, URISyntaxException {
        var file = directory.resolve("preparation.txt");
        var process = ChildJvm.start(List.of(), PreparationProbe.class, List.of(file.toString()));
        assertThat(process.waitFor()).as("the probe's exit status").isZero();
        var measured = read(file);

        assertThat(measured.keySet()).containsAll(PreparationProbe.KINDS);
        assertThat(figure(measured, PreparationProbe.CONTROL, CLASSES))
                .as("the control")
                .isPositive();
        for (var kind : PreparationProbe.KINDS) {
            if (kind.equals(PreparationProbe.CONTROL)) {
                continue;
            }
            assertThat(figure(measured, kind, CLASSES))
                    .as("classes of the first call of %s", kind)
                    .isZero();
            assertThat(figure(measured, kind, LATER_CLASSES))
                    .as("classes of the later calls of %s", kind)
                    .isLessThanOrEqualTo(CUSTOMIZED_CLASSES);
            assertThat(figure(measured, kind, STEADY_CLASSES))
                    .as("classes of the steady calls of %s", kind)
                    .isZero();
        }
        for (var kind : PreparationProbe.LINKED_KINDS) {
            assertThat(figure(measured, kind, FIRST))
                    .as("first call of %s", kind)
                    .isLessThanOrEqualTo(figure(measured, kind, SECOND));
        }
        for (var kind : PreparationProbe.CACHING_KINDS) {
            assertThat(figure(measured, kind, FIRST))
                    .as("first call of %s", kind)
                    .isLessThanOrEqualTo(figure(measured, kind, SECOND) + CACHING_ALLOWANCE);
        }
    }

    private static Map<String, long[]> read(Path file) throws IOException {
        var measured = new HashMap<String, long[]>();
        for (var line : Files.readAllLines(file)) {
            var separator = line.indexOf('=');
            var name = line.substring(0, separator);
            if (PreparationProbe.KINDS.contains(name)) {
                var parts = line.substring(separator + 1).split(",", -1);
                var figures = new long[parts.length];
                for (var index = 0; index < parts.length; index++) {
                    figures[index] = Long.parseLong(parts[index]);
                }
                measured.put(name, figures);
            }
        }
        return measured;
    }

    private static long figure(Map<String, long[]> measured, String kind, int index) {
        return Objects.requireNonNull(measured.get(kind), kind)[index];
    }
}
