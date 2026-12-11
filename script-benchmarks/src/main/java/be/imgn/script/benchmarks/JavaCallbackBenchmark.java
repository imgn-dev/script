package be.imgn.script.benchmarks;

import be.imgn.script.Engine;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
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

/// A Java loop of 1,000 calls of a callback: a script lambda the script passed to a host method as an
/// `IntUnaryOperator`, called through the proxy the engine made for it, each call a host entry; against a Java
/// lambda held by a field. Reported only.
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
public class JavaCallbackBenchmark {

    private static final int COUNT = 1_000;

    private static final String SCRIPT = """
            callbacks.keep(fn(x) => x + 1);
            """;

    private final IntUnaryOperator script;

    // Not final, so that the JIT cannot treat the lambda as a constant.
    private IntUnaryOperator java = x -> x + 1;

    // Not final, so that the JIT cannot fold it into the loops as a constant.
    private int count = COUNT;

    /// Loads the script, which passes its callback to the host.
    public JavaCallbackBenchmark() {
        var engine = Engine.builder()
                .declareClass(IntUnaryOperator.class)
                .declareClass(CallbackStore.class)
                .build();
        var store = new CallbackStore();
        var vm = engine.newVm(_ -> {});
        vm.defineReadOnlyVariable("callbacks", ScriptType.of(CallbackStore.class), store);
        vm.load(Source.of("callbacks.script", SCRIPT));
        script = store.callback();
    }

    /// The calls of the script's callback.
    @Benchmark
    public int scriptCall() {
        var sum = 0;
        for (var i = 0; i < count; i++) {
            sum += script.applyAsInt(i);
        }
        return sum;
    }

    /// The calls of the Java lambda.
    @Benchmark
    public int javaCall() {
        var sum = 0;
        for (var i = 0; i < count; i++) {
            sum += java.applyAsInt(i);
        }
        return sum;
    }

    /// The host object to which the script passes its callback, as the VM's read-only variable `callbacks`.
    public static final class CallbackStore {

        private IntUnaryOperator kept = x -> x;

        /// Keeps `callback` until the next call.
        ///
        /// @param callback the callback to keep
        public void keep(IntUnaryOperator callback) {
            kept = callback;
        }

        IntUnaryOperator callback() {
            return kept;
        }
    }
}
