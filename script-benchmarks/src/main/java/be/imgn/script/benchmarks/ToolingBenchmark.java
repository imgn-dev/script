package be.imgn.script.benchmarks;

import be.imgn.script.ConsoleResult;
import be.imgn.script.Engine;
import be.imgn.script.Inspection;
import be.imgn.script.Source;
import be.imgn.script.SourceAnalysis;
import be.imgn.script.Vm;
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

/// The tools of milestone 9 on the populated [RealisticState]: what a debug overlay, a console or an editor pays,
/// reported, without thresholds.
///
/// - **inspect**: `vm.inspect()`, the snapshot of every module's variables, functions and types, of the globals and
///   of the handlers, each collection shown up to its first 100 elements (design 2);
/// - **consoleLine**: `vm.console` of a line in the scope of the module `world` that reads a private variable and an
///   element's field, cached after its first run, with its result's inspection text (design 5);
/// - **analyze**: `engine.analyze` of the source of `world`, which imports `rules`, against the VM's definitions:
///   tokens, the syntax tree, the diagnostics and the symbols (design 6).
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
public class ToolingBenchmark {

    private static final String CONSOLE_LINE = "hurts + entities[42].health";

    private final Engine engine = RealisticState.engineBuilder().build();

    private final Vm vm = RealisticState.loaded(engine);

    private final Source world = RealisticState.sources().stream()
            .filter(source -> source.name().equals("world.script"))
            .findFirst()
            .orElseThrow();

    /// Populates the realistic state.
    public ToolingBenchmark() {
        RealisticState.populate(vm);
    }

    /// The inspection of the populated VM.
    @Benchmark
    public Inspection inspect() {
        return vm.inspect();
    }

    /// A cached console line in the scope of `world`.
    @Benchmark
    public ConsoleResult consoleLine() {
        return vm.console("world", CONSOLE_LINE);
    }

    /// The analysis of the module `world`.
    @Benchmark
    public SourceAnalysis analyze() {
        return engine.analyze(world, vm.definitions());
    }
}
