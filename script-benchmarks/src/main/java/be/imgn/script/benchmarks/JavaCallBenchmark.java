package be.imgn.script.benchmarks;

import be.imgn.script.Source;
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

/// Loops of 1000 steps in which a script calls members of Java classes declared on the engine, each against the same
/// loop in Java: an instance getter and setter (`cell.get() * 31 + i`, wrapping), a static method
/// (`total = Mixer.mix(total, i)`), and a static method whose exception is mapped to a result, on its normal path
/// (`if let Ok(next) = Mixer.checkedMix(total, i) { total = next; }`, against a `try`/`catch` in Java).
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
public class JavaCallBenchmark {

    private static final int STEPS = 1000;

    private static final int MULTIPLIER = 31;

    private static final String SCRIPT = """
            export fn getterAndSetter(cell: Cell, steps: i32) -> i32 {
                cell.set(0);
                for i in 0..steps {
                    cell.set(math.wrappingAdd(math.wrappingMul(cell.get(), 31), i));
                }
                return cell.get();
            }

            export fn staticMethod(steps: i32) -> i32 {
                var total = 0;
                for i in 0..steps {
                    total = Mixer.mix(total, i);
                }
                return total;
            }

            export fn mappedCall(steps: i32) -> i32 {
                var total = 0;
                for i in 0..steps {
                    if let Ok(next) = Mixer.checkedMix(total, i) {
                        total = next;
                    }
                }
                return total;
            }
            """;

    private final CellLoop getterAndSetter;

    private final Loop staticMethod;

    private final Loop mappedCall;

    private final Cell cell = new Cell();

    // Not final, so that javac cannot fold it into the Java loops as a constant.
    private int steps = STEPS;

    /// Declares the classes, then loads the script, which uses them.
    public JavaCallBenchmark() {
        var engine = Scripts.builder()
                .declareClass(Cell.class)
                .declareClass(Mixer.class, mixer -> mixer.mapException("checkedMix", MixException.class))
                .build();
        var vm = engine.newVm(_ -> {});
        vm.load(Source.of("calls.script", SCRIPT));
        getterAndSetter = vm.function("calls", "getterAndSetter", CellLoop.class);
        staticMethod = vm.function("calls", "staticMethod", Loop.class);
        mappedCall = vm.function("calls", "mappedCall", Loop.class);
    }

    /// The script loop calling the getter and setter of a Java object.
    @Benchmark
    public int scriptGetterAndSetter() {
        return getterAndSetter.run(cell, steps);
    }

    /// The same loop in Java.
    @Benchmark
    public int javaGetterAndSetter() {
        cell.set(0);
        for (var i = 0; i < steps; i++) {
            cell.set(cell.get() * MULTIPLIER + i);
        }
        return cell.get();
    }

    /// The script loop calling a static method.
    @Benchmark
    public int scriptStaticMethod() {
        return staticMethod.run(steps);
    }

    /// The same loop in Java.
    @Benchmark
    public int javaStaticMethod() {
        var total = 0;
        for (var i = 0; i < steps; i++) {
            total = Mixer.mix(total, i);
        }
        return total;
    }

    /// The script loop calling a static method with a mapped exception, which it never throws here.
    @Benchmark
    public int scriptMappedCall() {
        return mappedCall.run(steps);
    }

    /// The same loop in Java, catching the exception.
    @Benchmark
    public int javaMappedCall() {
        var total = 0;
        for (var i = 0; i < steps; i++) {
            try {
                total = Mixer.checkedMix(total, i);
            } catch (MixException _) {
                // Never thrown here: the script's 'if let Ok' keeps the total too.
            }
        }
        return total;
    }

    /// The signature of the script functions without an object.
    @FunctionalInterface
    public interface Loop {
        int run(int steps);
    }

    /// The signature of the script function on a cell.
    @FunctionalInterface
    public interface CellLoop {
        int run(Cell cell, int steps);
    }

    /// A Java object holding an `int`, declared on the engine.
    public static final class Cell {

        private int value;

        /// Creates a cell holding 0.
        public Cell() {}

        /// {@return the value}
        public int get() {
            return value;
        }

        /// Sets the value.
        ///
        /// @param newValue the value
        public void set(int newValue) {
            value = newValue;
        }
    }

    /// Static methods, declared on the engine.
    public static final class Mixer {

        private Mixer() {}

        /// {@return `total * 31 + step`}
        ///
        /// @param total the total so far
        /// @param step the step
        public static int mix(int total, int step) {
            return total * MULTIPLIER + step;
        }

        /// {@return `total * 31 + step`}
        ///
        /// @param total the total so far
        /// @param step the step
        /// @throws MixException if `step` is negative, which the benchmark never passes
        public static int checkedMix(int total, int step) throws MixException {
            if (step < 0) {
                throw new MixException("negative step " + step);
            }
            return total * MULTIPLIER + step;
        }
    }

    /// The exception of [Mixer#checkedMix(int, int)], mapped to a result for scripts.
    public static final class MixException extends Exception {

        @Serial
        private static final long serialVersionUID = 1L;

        /// Creates the exception.
        ///
        /// @param message what went wrong
        public MixException(String message) {
            super(message);
        }
    }
}
