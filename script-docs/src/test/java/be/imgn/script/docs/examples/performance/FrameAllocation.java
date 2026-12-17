package be.imgn.script.docs.examples.performance;

import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;

/// Measures what a frame of the swarm allocates on the JVM's heap, as a test of the game would.
final class FrameAllocation {

    private FrameAllocation() {}

    /// Returns the fewest bytes the thread allocated in a thousand frames, over three runs, once the JIT has
    /// compiled them.
    static long bytesPerThousandFrames(Swarm swarm) {
        var threads = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        // Warm-up: the JIT compiles the frame's code.
        for (var frame = 0; frame < 20_000; frame++) {
            swarm.frame(0.016f);
        }
        var fewest = Long.MAX_VALUE;
        for (var run = 0; run < 3; run++) {
            var before = threads.getCurrentThreadAllocatedBytes();
            for (var frame = 0; frame < 1_000; frame++) {
                swarm.frame(0.016f);
            }
            fewest = Math.min(fewest, threads.getCurrentThreadAllocatedBytes() - before);
        }
        return fewest;
    }
}
