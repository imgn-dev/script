package be.imgn.script.benchmarks;

import be.imgn.script.Engine;
import java.util.concurrent.TimeUnit;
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

/// Calls through function values in a loop of 10,000 steps, against the same calls through Java lambdas:
///
/// - **callMegamorphic**: four different values `fn(i32) -> i32` read from a module variable's `List` in
///   turn, against an `IntUnaryOperator[]` of four lambdas, whose call site C2 sees as megamorphic;
/// - **callMonomorphic**, reported: one value held by a module variable, against one Java lambda held by a
///   field, which C2 inlines.
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
public class FunctionValueBenchmark {

    private static final int COUNT = 10_000;

    private static final int OPERATIONS = 4;

    private static final String SCRIPT = """
            var operations: List<fn(i32) -> i32> = [
                fn(x: i32) => x + 1,
                fn(x: i32) => x * 2,
                fn(x: i32) => x - 1,
                fn(x: i32) => x / 2,
            ];

            var single: fn(i32) -> i32 = fn(x: i32) => x + 1;

            export fn callMegamorphic(count: i32) -> i32 {
                var sum = 0;
                for i in 0..count {
                    sum += operations[i % 4](i);
                }
                return sum;
            }

            export fn callMonomorphic(count: i32) -> i32 {
                var sum = 0;
                for i in 0..count {
                    sum += single(i);
                }
                return sum;
            }
            """;

    private final IntUnaryOperator callMegamorphic;

    private final IntUnaryOperator callMonomorphic;

    private final IntUnaryOperator[] operations = {x -> x + 1, x -> x * 2, x -> x - 1, x -> x / 2};

    // Not final, so that the JIT cannot treat the lambda as a constant.
    private IntUnaryOperator single = x -> x + 1;

    // Not final, so that the JIT cannot fold it into the loops as a constant.
    private int count = COUNT;

    /// Loads the script.
    public FunctionValueBenchmark() {
        var vm = Scripts.loaded(Engine.create(), "values", SCRIPT);
        callMegamorphic = vm.function("values", "callMegamorphic", IntUnaryOperator.class);
        callMonomorphic = vm.function("values", "callMonomorphic", IntUnaryOperator.class);
    }

    /// The script's calls through four values in turn.
    @Benchmark
    public int scriptCallMegamorphic() {
        return callMegamorphic.applyAsInt(count);
    }

    /// The same calls through four Java lambdas in turn.
    @Benchmark
    public int javaCallMegamorphic() {
        var sum = 0;
        for (var i = 0; i < count; i++) {
            sum += operations[i % OPERATIONS].applyAsInt(i);
        }
        return sum;
    }

    /// The script's calls through one value, reported.
    @Benchmark
    public int scriptCallMonomorphic() {
        return callMonomorphic.applyAsInt(count);
    }

    /// The same calls through one Java lambda, reported.
    @Benchmark
    public int javaCallMonomorphic() {
        var sum = 0;
        for (var i = 0; i < count; i++) {
            sum += single.applyAsInt(i);
        }
        return sum;
    }
}
