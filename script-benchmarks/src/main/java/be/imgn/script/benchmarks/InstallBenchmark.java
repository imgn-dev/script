package be.imgn.script.benchmarks;

import be.imgn.script.CompiledModule;
import be.imgn.script.Engine;
import be.imgn.script.Vm;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

/// The installation of the ten modules of the [RealisticState], compiled before, into a new VM: `vm.install` of
/// each, its initialiser included. It uses only what milestone 6 has, so that it runs on the jars of both
/// milestones and tells what milestone 7 added to an installation.
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
public class InstallBenchmark {

    private final Engine engine = RealisticState.engineBuilder().build();
    private final List<CompiledModule> modules =
            engine.compileAll(RealisticState.sources(), engine.newVm(_ -> {}).definitions());

    /// The installation of the ten modules.
    @Benchmark
    public Vm install(FreshVm fresh) {
        var vm = fresh.vm();
        for (var module : modules) {
            vm.install(module);
        }
        return vm;
    }

    /// A new VM of the benchmark's engine for each invocation.
    @State(Scope.Thread)
    public static class FreshVm {

        private Vm vm = Scripts.builder().build().newVm(_ -> {});

        /// Makes the VM of the next invocation.
        ///
        /// @param benchmark the benchmark, whose engine makes it
        @Setup(Level.Invocation)
        public void create(InstallBenchmark benchmark) {
            vm = benchmark.engine.newVm(_ -> {});
        }

        Vm vm() {
            return vm;
        }
    }
}
