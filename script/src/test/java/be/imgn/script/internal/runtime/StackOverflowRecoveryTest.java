package be.imgn.script.internal.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URISyntaxException;
import java.util.List;
import org.junit.jupiter.api.Test;

/// A stack overflow deep in script code must not leave any class half-initialised (design 4). The test JVM's classes
/// are already initialised, so the check runs in a fresh JVM: [OverflowProbe].
class StackOverflowRecoveryTest {

    @Test
    void anOverflowAtTheEdgeOfTheStackLeavesTheRuntimeUsable()
            throws IOException, InterruptedException, URISyntaxException {
        // Interpreted only, so that frames keep their size and the edge of the stack stays where the probe found it.
        var process = ChildJvm.start(List.of("-Xint"), OverflowProbe.class, List.of());

        assertThat(process.waitFor()).isEqualTo(OverflowProbe.SUCCESS);
    }
}
