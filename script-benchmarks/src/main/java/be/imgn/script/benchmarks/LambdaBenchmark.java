package be.imgn.script.benchmarks;

import be.imgn.script.Engine;
import java.util.concurrent.TimeUnit;
import java.util.function.IntSupplier;
import java.util.function.IntUnaryOperator;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

/// Lambdas that capture:
///
/// - **scoped**: a frame function passes a lambda capturing a local list of 1,000 `f32`s and a local `f32`
///   to a helper that calls it once per element, so the lambda's value is a scoped value on the VM's arena;
///   against the same helper in Java taking a capturing lambda over a `float[]`, whose allocation escape
///   analysis removes once the helper is inlined;
/// - **create**, reported: each call stores a new lambda capturing two `i32`s into a module variable and
///   calls it, which allocates its value and its capture array; against a Java lambda capturing two `int`s,
///   stored into a field and called.
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
public class LambdaBenchmark {

    private static final int COUNT = 1_000;

    private static final float WEIGHT_STEP = 0.5f;

    private static final float SCALE = 0.25f;

    private static final float DOUBLE = 2.0f;

    private static final String SCRIPT = """
            var weights = makeWeights();
            var kept: fn() -> i32 = fn() => 0;

            fn makeWeights() -> List<f32> {
                var made: List<f32> = [];
                for i in 0..1000 {
                    made.add(f32(i) * 0.5);
                }
                return made;
            }

            fn sumOver(count: i32, weight: fn(i32) -> f32) -> f32 {
                var sum = 0.0;
                for i in 0..count {
                    sum += weight(i);
                }
                return sum;
            }

            export fn scoped(scale: f32) -> f32 {
                let values = weights;
                let factor = scale * 2.0;
                return sumOver(values.length, fn(i) => values[i] * factor);
            }

            export fn create(n: i32) -> i32 {
                let first = n;
                let second = n + 1;
                kept = fn() => first + second;
                return kept();
            }
            """;

    private final Weighting scoped;

    private final IntUnaryOperator create;

    private final float[] weights = new float[COUNT];

    private IntSupplier kept = () -> 0;

    // Not final, so that the JIT cannot fold them into the code as constants.
    private float scale = SCALE;

    private int number = 1;

    /// Loads the script and fills the Java weights as the script fills its own.
    public LambdaBenchmark() {
        var vm = Scripts.loaded(Engine.create(), "lambdas", SCRIPT);
        scoped = vm.function("lambdas", "scoped", Weighting.class);
        create = vm.function("lambdas", "create", IntUnaryOperator.class);
        for (var i = 0; i < COUNT; i++) {
            weights[i] = i * WEIGHT_STEP;
        }
    }

    /// The script's frame function passing a scoped lambda to its helper.
    @Benchmark
    public float scriptScoped() {
        return scoped.weigh(scale);
    }

    /// The same frame and helper in Java, with a capturing lambda.
    @Benchmark
    public float javaScoped() {
        var values = weights;
        var factor = scale * DOUBLE;
        return sumOver(values.length, i -> values[i] * factor);
    }

    /// The script's creation of a stored lambda, reported.
    @Benchmark
    public int scriptCreate() {
        return create.applyAsInt(number);
    }

    /// The same creation of a stored Java lambda, reported.
    @Benchmark
    public int javaCreate() {
        var first = number;
        var second = number + 1;
        kept = () -> first + second;
        return kept.getAsInt();
    }

    private static float sumOver(int count, IndexWeight weight) {
        var sum = 0.0f;
        for (var i = 0; i < count; i++) {
            sum += weight.at(i);
        }
        return sum;
    }

    /// The signature of the script's frame function.
    @FunctionalInterface
    public interface Weighting {
        float weigh(float scale);
    }

    /// A weight per index, the Java form of `fn(i32) -> f32`.
    @FunctionalInterface
    private interface IndexWeight {
        float at(int index);
    }
}
