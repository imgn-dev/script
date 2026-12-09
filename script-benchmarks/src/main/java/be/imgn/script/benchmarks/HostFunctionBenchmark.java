package be.imgn.script.benchmarks;

import be.imgn.script.Engine;
import be.imgn.script.Source;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.concurrent.TimeUnit;
import java.util.function.IntBinaryOperator;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

/// A loop of 1000 steps calling a small host function at each step (`total = mix(total, i)`), against the same loop
/// in Java calling the same static method. The script calls the function in three forms: defined on the VM with a
/// method handle (a mutable call site) and with a lambda, and defined on the engine with a method handle (a
/// constant call site).
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
public class HostFunctionBenchmark {

    private static final int STEPS = 1000;

    private static final int MULTIPLIER = 31;

    private static final String SCRIPT = """
            export fn vmHandle(steps: i32) -> i32 {
                var total = 0;
                for i in 0..steps {
                    total = vm.mix(total, i);
                }
                return total;
            }

            export fn vmLambda(steps: i32) -> i32 {
                var total = 0;
                for i in 0..steps {
                    total = vm.mixLambda(total, i);
                }
                return total;
            }

            export fn engineHandle(steps: i32) -> i32 {
                var total = 0;
                for i in 0..steps {
                    total = engine.mix(total, i);
                }
                return total;
            }
            """;

    private final Loop vmHandle;

    private final Loop vmLambda;

    private final Loop engineHandle;

    private final int steps = STEPS;

    /// Defines the host functions, then loads the script, which calls them.
    public HostFunctionBenchmark() {
        var mix = mixHandle();
        var engine = Engine.builder().defineFunction("engine.mix", mix).build();
        var vm = engine.newVm(_ -> {});
        vm.defineFunction("vm.mix", mix);
        vm.defineFunction("vm.mixLambda", IntBinaryOperator.class, HostFunctionBenchmark::mix);
        vm.load(Source.of("host.script", SCRIPT));
        vmHandle = vm.function("host", "vmHandle", Loop.class);
        vmLambda = vm.function("host", "vmLambda", Loop.class);
        engineHandle = vm.function("host", "engineHandle", Loop.class);
    }

    /// The script, calling a VM function defined with a method handle.
    @Benchmark
    public int scriptVmHandle() {
        return vmHandle.run(steps);
    }

    /// The script, calling a VM function defined with a lambda.
    @Benchmark
    public int scriptVmLambda() {
        return vmLambda.run(steps);
    }

    /// The script, calling an engine function defined with a method handle.
    @Benchmark
    public int scriptEngineHandle() {
        return engineHandle.run(steps);
    }

    /// The loop in Java.
    @Benchmark
    public int java() {
        var total = 0;
        for (var i = 0; i < steps; i++) {
            total = mix(total, i);
        }
        return total;
    }

    private static int mix(int total, int step) {
        return total * MULTIPLIER + step;
    }

    private static MethodHandle mixHandle() {
        try {
            return MethodHandles.lookup()
                    .findStatic(
                            HostFunctionBenchmark.class, "mix", MethodType.methodType(int.class, int.class, int.class));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("the method mix cannot be found", e);
        }
    }

    /// The signature of the script functions.
    @FunctionalInterface
    public interface Loop {
        int run(int steps);
    }
}
