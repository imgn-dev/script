package be.imgn.script.benchmarks;

import be.imgn.script.CompiledModule;
import be.imgn.script.Engine;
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

/// `Vm.save` and `Vm.restore` of the [RealisticState], against the same data in plain Java written by hand into a
/// `ByteBuffer` and read back with length checks ([JavaState]):
///
/// - **save**: `vm.save()` of the populated VM, against [JavaState#write()];
/// - **restore**: `SavedVm.parse` and `vm.restore` of its save into a new VM, with the same compiled modules,
///   against [JavaState#read(byte\[\])];
/// - **restoreInstall**: the same of a save of the same modules with an empty state, the cost of installing the ten
///   modules without their initialisers, so that `restore` minus `restoreInstall` is the cost of the state.
///
/// Each restore gets a new VM, made before the invocation and not measured. The sizes of the saves are
/// [SaveSizes]'s.
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
public class SaveBenchmark {

    private final Engine engine = newEngine();
    private final Vm vm;
    private final List<CompiledModule> modules;
    private final byte[] realisticSave;
    private final byte[] emptySave;
    private final JavaState javaState = JavaState.populated();
    private final byte[] javaSave = javaState.write();

    /// Loads and populates the realistic state, and saves it and the same modules with an empty state.
    public SaveBenchmark() {
        emptySave = RealisticState.loaded(engine).save();
        vm = RealisticState.loaded(engine);
        RealisticState.populate(vm);
        realisticSave = vm.save();
        modules = engine.compileAll(
                RealisticState.sources(), engine.newVm(_ -> {}).definitions());
    }

    /// The benchmarks' engine: [RealisticState]'s, with a codec for [Token].
    static Engine newEngine() {
        return RealisticState.engineBuilder()
                .declareCodec("token", Token.class, new TokenCodec())
                .build();
    }

    /// The save of the realistic state.
    @Benchmark
    public byte[] save() {
        return vm.save();
    }

    /// The same data written by hand.
    @Benchmark
    public byte[] javaWrite() {
        return javaState.write();
    }

    /// The parse and restore of the realistic state's save into a new VM.
    @Benchmark
    public List<Mismatch> restore(FreshVm fresh) {
        return fresh.vm().restore(SavedVm.parse(realisticSave), modules);
    }

    /// The parse and restore of a save of the same modules with an empty state into a new VM.
    @Benchmark
    public List<Mismatch> restoreInstall(FreshVm fresh) {
        return fresh.vm().restore(SavedVm.parse(emptySave), modules);
    }

    /// The same data read back by hand.
    @Benchmark
    public JavaState javaRead() {
        return JavaState.read(javaSave);
    }

    /// A new VM of the benchmark's engine for each invocation.
    @State(Scope.Thread)
    public static class FreshVm {

        private Vm vm = Scripts.builder().build().newVm(_ -> {});

        /// Makes the VM of the next invocation.
        ///
        /// @param benchmark the benchmark, whose engine makes it
        @Setup(Level.Invocation)
        public void create(SaveBenchmark benchmark) {
            vm = benchmark.engine.newVm(_ -> {});
        }

        Vm vm() {
            return vm;
        }
    }
}
