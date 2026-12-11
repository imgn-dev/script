package be.imgn.script.benchmarks;

import be.imgn.script.Engine;
import be.imgn.script.Source;
import java.util.List;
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

/// A loop of 10,000 calls of a small exported function of an imported module, which go through the exporting
/// installation's script call site, against the same loop calling the same function declared in the calling
/// module.
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
public class ModuleBenchmark {

    private static final int COUNT = 10_000;

    private static final String RULES = """
            export fn damage(base: i32, bonus: i32) -> i32 {
                return base * 2 + bonus;
            }
            """;

    private static final String GAME = """
            import rules;

            fn damage(base: i32, bonus: i32) -> i32 {
                return base * 2 + bonus;
            }

            export fn crossModuleCall(count: i32) -> i32 {
                var sum = 0;
                for i in 0..count {
                    sum += rules.damage(i, 1);
                }
                return sum;
            }

            export fn localCall(count: i32) -> i32 {
                var sum = 0;
                for i in 0..count {
                    sum += damage(i, 1);
                }
                return sum;
            }
            """;

    private final IntUnaryOperator crossModuleCall;

    private final IntUnaryOperator localCall;

    // Not final, so that the JIT cannot fold it into the loops as a constant.
    private int count = COUNT;

    /// Loads the two modules together.
    public ModuleBenchmark() {
        var vm = Engine.create().newVm(_ -> {});
        vm.loadAll(List.of(Source.of("game.script", GAME), Source.of("rules.script", RULES)));
        crossModuleCall = vm.function("game", "crossModuleCall", IntUnaryOperator.class);
        localCall = vm.function("game", "localCall", IntUnaryOperator.class);
    }

    /// The calls of the imported module's function.
    @Benchmark
    public int scriptCrossModuleCall() {
        return crossModuleCall.applyAsInt(count);
    }

    /// The calls of the calling module's own function.
    @Benchmark
    public int scriptLocalCall() {
        return localCall.applyAsInt(count);
    }
}
