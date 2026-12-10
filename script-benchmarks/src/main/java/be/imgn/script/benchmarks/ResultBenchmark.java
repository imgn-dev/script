package be.imgn.script.benchmarks;

import be.imgn.script.Engine;
import java.io.Serial;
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

/// Loops of 1000 steps that store the `Result` of a mapped Java call in a local and then match it, on the `Ok` path
/// (the method returns) and on the `Err` path (the method throws its mapped exception at every step), against the
/// same loops in Java with a `try`/`catch` around the call. On the `Err` path, the exception that the host's method
/// creates, with its stack trace, is the host's allocation and most of the time.
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
public class ResultBenchmark {

    private static final int STEPS = 1000;

    private static final int MULTIPLIER = 31;

    private static final String SCRIPT = """
            export fn ok(steps: i32) -> i32 {
                var total = 0;
                for i in 0..steps {
                    let mixed = Blender.checkedMix(total, i);
                    total = match mixed {
                        Ok(next) => next,
                        Err(_) => total - 1,
                    };
                }
                return total;
            }

            export fn err(steps: i32) -> i32 {
                var total = 0;
                for i in 0..steps {
                    let mixed = Blender.checkedMix(total, -1 - i);
                    total = match mixed {
                        Ok(next) => next,
                        Err(_) => total - 1,
                    };
                }
                return total;
            }
            """;

    private final Loop ok;

    private final Loop err;

    // Not final, so that javac cannot fold it into the Java loops as a constant.
    private int steps = STEPS;

    /// Declares [Blender], then loads the script, which calls it.
    public ResultBenchmark() {
        var engine = Engine.builder()
                .declareClass(Blender.class, blender -> blender.mapException("checkedMix", BlendException.class))
                .build();
        var vm = Scripts.loaded(engine, "results", SCRIPT);
        ok = vm.function("results", "ok", Loop.class);
        err = vm.function("results", "err", Loop.class);
    }

    /// The script loop on the `Ok` path.
    @Benchmark
    public int scriptOk() {
        return ok.run(steps);
    }

    /// The same loop in Java.
    @Benchmark
    public int javaOk() {
        var total = 0;
        for (var i = 0; i < steps; i++) {
            try {
                total = Blender.checkedMix(total, i);
            } catch (BlendException _) {
                total = total - 1;
            }
        }
        return total;
    }

    /// The script loop on the `Err` path.
    @Benchmark
    public int scriptErr() {
        return err.run(steps);
    }

    /// The same loop in Java.
    @Benchmark
    public int javaErr() {
        var total = 0;
        for (var i = 0; i < steps; i++) {
            try {
                total = Blender.checkedMix(total, -1 - i);
            } catch (BlendException _) {
                total = total - 1;
            }
        }
        return total;
    }

    /// The signature of the script functions.
    @FunctionalInterface
    public interface Loop {
        int run(int steps);
    }

    /// A static method with a checked exception, declared on the engine.
    public static final class Blender {

        private Blender() {}

        /// {@return `total * 31 + step`}
        ///
        /// @param total the total so far
        /// @param step the step
        /// @throws BlendException if `step` is negative
        public static int checkedMix(int total, int step) throws BlendException {
            if (step < 0) {
                throw new BlendException("negative step");
            }
            return total * MULTIPLIER + step;
        }
    }

    /// The exception of [Blender#checkedMix(int, int)], mapped to a result for scripts.
    public static final class BlendException extends Exception {

        @Serial
        private static final long serialVersionUID = 1L;

        /// Creates the exception.
        ///
        /// @param message what went wrong
        public BlendException(String message) {
            super(message);
        }
    }
}
