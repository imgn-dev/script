package be.imgn.script.benchmarks;

import be.imgn.script.CompiledModule;
import be.imgn.script.Engine;
import be.imgn.script.Migration;
import be.imgn.script.Mismatch;
import be.imgn.script.SavedVm;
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

/// A hot reload of the module `rules`, which three modules import, in a VM that holds the [RealisticState]
/// (reported, without a threshold):
///
/// - **reload**: `vm.installReload` of the edited module, compiled before (the compilation not measured);
/// - **reloadEmpty**: the same in a VM of the same modules with an empty state, the part of the reload that does
///   not depend on the state;
/// - **endToEnd**: `vm.reload` of the edited source, its compilation included;
/// - **setupOnly**: nothing but the setup the others share, so that its allocation, subtracted from theirs, leaves
///   theirs.
///
/// Each invocation gets a new VM into which the realistic save, or the empty one, is restored, before the
/// invocation and not measured.
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
public class ReloadBenchmark {

    private final Engine engine = SaveBenchmark.newEngine();
    private final List<CompiledModule> modules;
    private final List<CompiledModule> editedRules;
    private final SavedVm realisticSave;
    private final SavedVm emptySave;

    /// Saves the realistic state and the same modules with an empty state, and compiles the edited module.
    public ReloadBenchmark() {
        emptySave = SavedVm.parse(RealisticState.loaded(engine).save());
        var vm = RealisticState.loaded(engine);
        RealisticState.populate(vm);
        realisticSave = SavedVm.parse(vm.save());
        modules = engine.compileAll(
                RealisticState.sources(), engine.newVm(_ -> {}).definitions());
        editedRules = engine.compileReload(List.of(RealisticState.editedRules()), vm.definitions());
    }

    /// The reload of the compiled edited module in the realistic VM.
    @Benchmark
    public List<Mismatch> reload(RealisticVm state) {
        return state.vm().installReload(editedRules, Migration.DEFAULT);
    }

    /// The reload of the compiled edited module in a VM of the same modules with an empty state.
    @Benchmark
    public List<Mismatch> reloadEmpty(EmptyVm state) {
        return state.vm().installReload(editedRules, Migration.DEFAULT);
    }

    /// The reload of the edited source in the realistic VM, its compilation included.
    @Benchmark
    public List<Mismatch> endToEnd(RealisticVm state) {
        return state.vm().reload(List.of(RealisticState.editedRules()));
    }

    /// The realistic VM, made by the setup alone.
    @Benchmark
    public Vm setupOnly(RealisticVm state) {
        return state.vm();
    }

    /// A new VM holding the realistic state for each invocation.
    @State(Scope.Thread)
    public static class RealisticVm {

        private Vm vm = Scripts.builder().build().newVm(_ -> {});

        /// Restores the realistic save into a new VM for the next invocation.
        ///
        /// @param benchmark the benchmark, which holds the save and the modules
        @Setup(Level.Invocation)
        public void create(ReloadBenchmark benchmark) {
            vm = benchmark.engine.newVm(_ -> {});
            vm.restore(benchmark.realisticSave, benchmark.modules);
        }

        Vm vm() {
            return vm;
        }
    }

    /// A new VM of the same modules with an empty state for each invocation.
    @State(Scope.Thread)
    public static class EmptyVm {

        private Vm vm = Scripts.builder().build().newVm(_ -> {});

        /// Restores the empty save into a new VM for the next invocation.
        ///
        /// @param benchmark the benchmark, which holds the save and the modules
        @Setup(Level.Invocation)
        public void create(ReloadBenchmark benchmark) {
            vm = benchmark.engine.newVm(_ -> {});
            vm.restore(benchmark.emptySave, benchmark.modules);
        }

        Vm vm() {
            return vm;
        }
    }
}
