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

/// One call per operation of an exported function taking and returning a `vec3`, through `vm.function` with an
/// interface on [Vec3], the primary record of `vec3`: the call goes through the function's bridge, which takes the
/// argument record apart and builds the result record. Against a `vm.function` call of an exported function taking
/// three `f32` and returning one, and a direct Java call of a method taking and returning a [Vec3].
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
public class BridgeBenchmark {

    private static final float HALF = 0.5f;

    private static final float OFFSET_Y = 2.0f;

    private static final float OFFSET_Z = 3.0f;

    private static final String SCRIPT = """
            export fn shift(position: vec3) -> vec3 {
                return position * 0.5 + vec3(1.0, 2.0, 3.0);
            }

            export fn shiftFloats(x: f32, y: f32, z: f32) -> f32 {
                return x * 0.5 + y * 0.5 + z * 0.5;
            }
            """;

    private static final Vec3 OFFSET = new Vec3(1.0f, OFFSET_Y, OFFSET_Z);

    private final Shift records;

    private final FloatShift floats;

    // Not final, so that the JIT cannot fold the calls' arguments as constants.
    private Vec3 position = new Vec3(1.0f, OFFSET_Y, OFFSET_Z);

    /// Maps [Vec3] to `vec3`, then loads the script.
    public BridgeBenchmark() {
        var engine = Engine.builder().mapRecord(Vec3.class, "vec3").build();
        var vm = Scripts.loaded(engine, "bridges", SCRIPT);
        records = vm.function("bridges", "shift", Shift.class);
        floats = vm.function("bridges", "shiftFloats", FloatShift.class);
    }

    /// The script function on records, through its bridge.
    @Benchmark
    public Vec3 scriptRecords() {
        return records.apply(position);
    }

    /// The script function on three `float`s.
    @Benchmark
    public float scriptFloats() {
        return floats.apply(position.x(), position.y(), position.z());
    }

    /// The same function in Java, called directly.
    @Benchmark
    public Vec3 java() {
        return shift(position);
    }

    private static Vec3 shift(Vec3 position) {
        return position.times(HALF).plus(OFFSET);
    }

    /// The signature of the script function on records.
    @FunctionalInterface
    public interface Shift {
        Vec3 apply(Vec3 position);
    }

    /// The signature of the script function on `float`s.
    @FunctionalInterface
    public interface FloatShift {
        float apply(float x, float y, float z);
    }
}
