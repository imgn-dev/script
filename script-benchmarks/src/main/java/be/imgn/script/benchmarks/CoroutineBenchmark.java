package be.imgn.script.benchmarks;

import be.imgn.script.CompiledModule;
import be.imgn.script.Engine;
import be.imgn.script.Mismatch;
import be.imgn.script.SavedVm;
import be.imgn.script.Source;
import be.imgn.script.Vm;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.IntConsumer;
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

/// Coroutines (milestone 10 design 9), each row through the entry points a host uses:
///
/// - **startWithoutSuspending** against **plainCall**: an exported function that starts a coroutine whose body
///   returns without suspending, against one that calls a plain function with the same body: the price of `start`,
///   a frame and the resume method's call;
/// - **startSuspendResume**: an exported function that starts a coroutine, which suspends with `wait next;`, then
///   the tick that resumes it, and it finishes; **emptyTick** is a tick with no coroutine, the fixed part of that;
/// - **tick**: one tick of a VM holding [#COROUTINES] coroutines, each resuming and suspending again in a loop,
///   against **javaTick**, the same over hand-written Java state machines ([JavaStateMachine]);
/// - **save** and **restore** of a VM holding [#COROUTINES] suspended coroutines, each with its parameters and a
///   local in its frame.
///
/// Every row reports its allocation with `-prof gc`: a tick resuming suspended coroutines allocates nothing, and a
/// start allocates only the frame and its arrays.
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
public class CoroutineBenchmark {

    /// The coroutines of the tick and the saves.
    static final int COROUTINES = 2_000;

    /// The seconds of game time of each tick.
    private static final float TICK_SECONDS = 0.016f;

    private static final String MODULE = "scenes";

    private static final String SCRIPT = """
            var total = 0;

            coroutine fn quick(n: i32) {
                total += n;
            }

            fn plain(n: i32) {
                total += n;
            }

            coroutine fn once(n: i32) {
                wait next;
                total += n;
            }

            coroutine fn loop(n: i32) {
                while true {
                    wait next;
                    total += n;
                }
            }

            coroutine fn walker(id: i32, name: string) {
                var steps = 0;
                while true {
                    wait next;
                    steps += id;
                }
            }

            export fn viaStart(n: i32) {
                start quick(n);
            }

            export fn viaCall(n: i32) {
                plain(n);
            }

            export fn startOnce(n: i32) {
                start once(n);
            }

            export fn startLoops(count: i32) {
                for i in 0..count {
                    start loop(1);
                }
            }

            export fn startWalkers(count: i32) {
                for i in 0..count {
                    start walker(i, "walker ${i}");
                }
            }
            """;

    private final Engine engine = Scripts.builder().build();
    private final Vm startVm = Scripts.loaded(engine, MODULE, SCRIPT);
    private final IntConsumer viaStart = startVm.function(MODULE, "viaStart", IntConsumer.class);
    private final IntConsumer viaCall = startVm.function(MODULE, "viaCall", IntConsumer.class);
    private final IntConsumer startOnce = startVm.function(MODULE, "startOnce", IntConsumer.class);
    private final Vm emptyVm = Scripts.loaded(engine, MODULE, SCRIPT);
    private final Vm tickVm = Scripts.loaded(engine, MODULE, SCRIPT);
    private final JavaStateMachine.Scheduler javaScheduler = JavaStateMachine.Scheduler.of(COROUTINES);
    private final Vm savedVm = Scripts.loaded(engine, MODULE, SCRIPT);
    private final List<CompiledModule> modules = List.of(engine.compile(
            Source.of(MODULE + ".script", SCRIPT), engine.newVm(_ -> {}).definitions()));
    private byte[] save = new byte[0];

    private int argument = 1;

    /// Starts the coroutines of the tick and of the saves, and saves the latter.
    @Setup
    public void setUp() {
        tickVm.function(MODULE, "startLoops", IntConsumer.class).accept(COROUTINES);
        tickVm.advance(TICK_SECONDS);
        savedVm.function(MODULE, "startWalkers", IntConsumer.class).accept(COROUTINES);
        savedVm.advance(TICK_SECONDS);
        save = savedVm.save();
        argument = 1;
    }

    /// A coroutine that returns without suspending, started by an exported function.
    @Benchmark
    public void startWithoutSuspending() {
        viaStart.accept(argument);
    }

    /// The same body in a plain function, called by an exported function.
    @Benchmark
    public void plainCall() {
        viaCall.accept(argument);
    }

    /// A coroutine started by an exported function, which suspends once, then the tick that resumes it, and it
    /// finishes.
    @Benchmark
    public void startSuspendResume() {
        startOnce.accept(argument);
        startVm.advance(TICK_SECONDS);
    }

    /// A tick of a VM without coroutines.
    @Benchmark
    public void emptyTick() {
        emptyVm.advance(TICK_SECONDS);
    }

    /// A tick resuming the [#COROUTINES] coroutines, each of which suspends again.
    @Benchmark
    public void tick() {
        tickVm.advance(TICK_SECONDS);
    }

    /// The same over hand-written Java state machines.
    @Benchmark
    public int javaTick() {
        return javaScheduler.tick();
    }

    /// The save of the VM holding [#COROUTINES] suspended coroutines.
    @Benchmark
    @OutputTimeUnit(TimeUnit.MICROSECONDS)
    public byte[] save() {
        return savedVm.save();
    }

    /// The parse and restore of that save into a new VM.
    @Benchmark
    @OutputTimeUnit(TimeUnit.MICROSECONDS)
    public List<Mismatch> restore(FreshVm fresh) {
        return fresh.vm().restore(SavedVm.parse(save), modules);
    }

    /// A new VM of the benchmark's engine for each invocation.
    @State(Scope.Thread)
    public static class FreshVm {

        private Vm vm = Scripts.builder().build().newVm(_ -> {});

        /// Makes the VM of the next invocation.
        ///
        /// @param benchmark the benchmark, whose engine makes it
        @Setup(Level.Invocation)
        public void create(CoroutineBenchmark benchmark) {
            vm = benchmark.engine.newVm(_ -> {});
        }

        Vm vm() {
            return vm;
        }
    }
}
