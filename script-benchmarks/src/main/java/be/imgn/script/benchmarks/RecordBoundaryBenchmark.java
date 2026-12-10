package be.imgn.script.benchmarks;

import be.imgn.script.Engine;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

/// Loops of 1000 steps that pass a `vec3` to a Java method, [BoundaryHost#keep(Vec3)], which takes the record mapped
/// to `vec3` and keeps it, so that the script builds one record per call; against the script calling the method's
/// `float` overload, and Java calling both overloads.
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
public class RecordBoundaryBenchmark {

    private static final int STEPS = 1000;

    private static final float Z = 2.0f;

    private static final String SCRIPT = """
            export fn records(steps: i32) -> f32 {
                for i in 0..steps {
                    BoundaryHost.keep(vec3(f32(i), 1.0, 2.0));
                }
                return BoundaryHost.keptRecordSum();
            }

            export fn floats(steps: i32) -> f32 {
                for i in 0..steps {
                    BoundaryHost.keep(f32(i), 1.0, 2.0);
                }
                return BoundaryHost.keptFloatSum();
            }
            """;

    private final Loop records;

    private final Loop floats;

    // Not final, so that javac cannot fold it into the Java loops as a constant.
    private int steps = STEPS;

    /// Maps [Vec3] to `vec3` and declares [BoundaryHost], then loads the script, which calls it.
    public RecordBoundaryBenchmark() {
        var engine = Engine.builder()
                .mapRecord(Vec3.class, "vec3")
                .declareClass(BoundaryHost.class)
                .build();
        var vm = Scripts.loaded(engine, "boundary", SCRIPT);
        records = vm.function("boundary", "records", Loop.class);
        floats = vm.function("boundary", "floats", Loop.class);
    }

    /// The script passing a `vec3` to the method taking a record.
    @Benchmark
    public float scriptRecord() {
        return records.run(steps);
    }

    /// The script passing three `f32` to the `float` overload.
    @Benchmark
    public float scriptFloats() {
        return floats.run(steps);
    }

    /// Java calling the method taking a record with a new record.
    @Benchmark
    public float javaRecord() {
        for (var i = 0; i < steps; i++) {
            BoundaryHost.keep(new Vec3(i, 1.0f, Z));
        }
        return BoundaryHost.keptRecordSum();
    }

    /// Java calling the `float` overload.
    @Benchmark
    public float javaFloats() {
        for (var i = 0; i < steps; i++) {
            BoundaryHost.keep(i, 1.0f, Z);
        }
        return BoundaryHost.keptFloatSum();
    }

    /// The signature of the script functions.
    @FunctionalInterface
    public interface Loop {
        float run(int steps);
    }
}
