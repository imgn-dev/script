package be.imgn.script.benchmarks;

import java.lang.invoke.MethodHandleProxies;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

/// The cost of calling a tiny script function from Java: through an entry point of `Vm.function`, against a direct
/// call of a Java static method and a call of that method through the same kind of method-handle proxy; and through
/// the same entry point in a VM of a timed engine, with its timing on and off.
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
public class CallOverheadBenchmark {

    private static final String SCRIPT = """
            export fn add(a: i32, b: i32) -> i32 {
                return a + b;
            }
            """;

    private Addition script = (a, b) -> 0;

    private Addition javaProxy = (a, b) -> 0;

    private int left = 1;

    private int right = 2;

    /// Loads the script, and makes a proxy of the Java method like the one of the script function.
    @Setup
    public void setUp() throws ReflectiveOperationException {
        script = Scripts.exportedFunction("calls", SCRIPT, "add", Addition.class);
        var handle = MethodHandles.lookup()
                .findStatic(CallOverheadBenchmark.class, "add", MethodType.methodType(int.class, int.class, int.class));
        javaProxy = MethodHandleProxies.asInterfaceInstance(Addition.class, handle);
        left = 1;
        right = 2;
    }

    /// The script function.
    @Benchmark
    public int script() {
        return script.add(left, right);
    }

    /// The script function, in a VM of a timed engine (milestone 9 design 4), whose entry charges the module's
    /// time: a state of its own, so that the other benchmarks' forks build no timed engine.
    @Benchmark
    public int scriptTimed(TimedScript timed) {
        return timed.function().add(left, right);
    }

    /// The script function, in a VM of a timed engine whose timing is off (`Vm.timing(false)`): it must cost what
    /// [#script()] costs.
    @Benchmark
    public int scriptTimingOff(TimingOffScript timingOff) {
        return timingOff.function().add(left, right);
    }

    /// The Java method, called directly.
    @Benchmark
    public int javaDirect() {
        return add(left, right);
    }

    /// The Java method, through a method-handle proxy.
    @Benchmark
    public int javaProxy() {
        return javaProxy.add(left, right);
    }

    private static int add(int a, int b) {
        return a + b;
    }

    /// The script function loaded in a VM of a timed engine.
    @State(Scope.Benchmark)
    public static class TimedScript {

        private final Addition function = Scripts.loaded(
                        Scripts.builder().timing(true).build(), "calls", SCRIPT)
                .function("calls", "add", Addition.class);

        Addition function() {
            return function;
        }
    }

    /// The script function loaded in a VM of a timed engine, whose timing is turned off.
    @State(Scope.Benchmark)
    public static class TimingOffScript {

        private final Addition function;

        /// Loads the script and turns the VM's timing off.
        public TimingOffScript() {
            var vm = Scripts.loaded(Scripts.builder().timing(true).build(), "calls", SCRIPT);
            vm.timing(false);
            function = vm.function("calls", "add", Addition.class);
        }

        Addition function() {
            return function;
        }
    }

    /// The signature of the script function.
    @FunctionalInterface
    public interface Addition {
        int add(int a, int b);
    }
}
