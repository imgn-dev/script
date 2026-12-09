package be.imgn.script.benchmarks;

import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

/// A damped spring driven by a sine force, simulated over 500 steps: a script function against the same code in
/// Java, with the same `f32` arithmetic and the same `StrictMath` functions the script's `math` uses.
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
public class SpringBenchmark {

    private static final int STEPS = 500;

    // The constants of the Java version, written as literals in the script.
    private static final float STIFFNESS = 40.0f;
    private static final float DAMPING = 0.8f;
    private static final float FRAMES_PER_SECOND = 60.0f;
    private static final float PHASE_STEP = 0.1f;

    private static final String SCRIPT = """
            export fn simulate(steps: i32) -> f32 {
                let stiffness = 40.0;
                let damping = 0.8;
                let dt = 1.0 / 60.0;
                var position = 1.0;
                var velocity = 0.0;
                for i in 0..steps {
                    let force = -stiffness * position - damping * velocity + math.sin(f32(i) * 0.1);
                    velocity += force * dt;
                    position += velocity * dt;
                }
                return position + math.sqrt(math.abs(velocity));
            }
            """;

    private Simulation script = _ -> 0;

    /// Loads the script.
    @Setup
    public void setUp() {
        script = Scripts.exportedFunction("spring", SCRIPT, "simulate", Simulation.class);
    }

    /// The script.
    @Benchmark
    public float script() {
        return script.simulate(STEPS);
    }

    /// The same code in Java.
    @Benchmark
    public float java() {
        return simulate(STEPS);
    }

    private static float simulate(int steps) {
        var stiffness = STIFFNESS;
        var damping = DAMPING;
        var dt = 1.0f / FRAMES_PER_SECOND;
        var position = 1.0f;
        var velocity = 0.0f;
        for (var i = 0; i < steps; i++) {
            var force = -stiffness * position - damping * velocity + (float) StrictMath.sin(i * PHASE_STEP);
            velocity += force * dt;
            position += velocity * dt;
        }
        return position + (float) StrictMath.sqrt(Math.abs(velocity));
    }

    /// The signature of the script function.
    @FunctionalInterface
    public interface Simulation {
        float simulate(int steps);
    }
}
