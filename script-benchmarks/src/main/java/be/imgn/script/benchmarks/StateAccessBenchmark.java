package be.imgn.script.benchmarks;

import be.imgn.script.ScriptType;
import be.imgn.script.Source;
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

/// A loop of 1000 steps that reads and writes one `i32` at each step (`counter * 31 + i`, wrapping), kept in a
/// module variable, a global variable or a local of a script function, against the same loop in Java on a field
/// and on a local.
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
public class StateAccessBenchmark {

    private static final int STEPS = 1000;

    private static final int MULTIPLIER = 31;

    private static final String SCRIPT = """
            var counter = 0;

            export fn moduleVariable(steps: i32) -> i32 {
                counter = 0;
                for i in 0..steps {
                    counter = math.wrappingAdd(math.wrappingMul(counter, 31), i);
                }
                return counter;
            }

            export fn globalVariable(steps: i32) -> i32 {
                game.counter = 0;
                for i in 0..steps {
                    game.counter = math.wrappingAdd(math.wrappingMul(game.counter, 31), i);
                }
                return game.counter;
            }

            export fn local(steps: i32) -> i32 {
                var counter = 0;
                for i in 0..steps {
                    counter = math.wrappingAdd(math.wrappingMul(counter, 31), i);
                }
                return counter;
            }
            """;

    private final Loop moduleVariable;

    private final Loop globalVariable;

    private final Loop local;

    private final int steps = STEPS;

    private int counter;

    /// Defines the global variable, then loads the script, which uses it.
    public StateAccessBenchmark() {
        var vm = Scripts.builder().build().newVm(_ -> {});
        vm.defineVariable("game.counter", ScriptType.I32, 0);
        vm.load(Source.of("state.script", SCRIPT));
        moduleVariable = vm.function("state", "moduleVariable", Loop.class);
        globalVariable = vm.function("state", "globalVariable", Loop.class);
        local = vm.function("state", "local", Loop.class);
    }

    /// The script loop on a module variable.
    @Benchmark
    public int scriptModuleVariable() {
        return moduleVariable.run(steps);
    }

    /// The script loop on a global variable defined by the host.
    @Benchmark
    public int scriptGlobalVariable() {
        return globalVariable.run(steps);
    }

    /// The script loop on a local.
    @Benchmark
    public int scriptLocal() {
        return local.run(steps);
    }

    /// The loop in Java, on a field.
    @Benchmark
    public int javaField() {
        counter = 0;
        for (var i = 0; i < steps; i++) {
            counter = counter * MULTIPLIER + i;
        }
        return counter;
    }

    /// The loop in Java, on a local.
    @Benchmark
    public int javaLocal() {
        var total = 0;
        for (var i = 0; i < steps; i++) {
            total = total * MULTIPLIER + i;
        }
        return total;
    }

    /// The signature of the script functions.
    @FunctionalInterface
    public interface Loop {
        int run(int steps);
    }
}
