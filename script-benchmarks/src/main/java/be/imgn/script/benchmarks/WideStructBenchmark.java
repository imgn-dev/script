package be.imgn.script.benchmarks;

import be.imgn.script.Engine;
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

/// A loop of 1000 steps that passes a struct of 24 scalars (12 `f32` and 12 `i32` fields) to a function returning a
/// copy of it, its fields rotated by one and one of each kind changed, against the same loop in Java on a record of
/// 24 components returned by a static method. The script function returns 23 of the scalars in return registers.
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
public class WideStructBenchmark {

    private static final int STEPS = 1000;

    private static final String SCRIPT = """
            struct Wide {
                a0: f32 = 0.0, a1: f32 = 0.0, a2: f32 = 0.0, a3: f32 = 0.0, a4: f32 = 0.0, a5: f32 = 0.0,
                a6: f32 = 0.0, a7: f32 = 0.0, a8: f32 = 0.0, a9: f32 = 0.0, a10: f32 = 0.0, a11: f32 = 0.0,
                n0: i32 = 0, n1: i32 = 0, n2: i32 = 0, n3: i32 = 0, n4: i32 = 0, n5: i32 = 0,
                n6: i32 = 0, n7: i32 = 0, n8: i32 = 0, n9: i32 = 0, n10: i32 = 0, n11: i32 = 0
            }

            fn rotate(wide: Wide, step: i32) -> Wide {
                return Wide {
                    a0: wide.a1, a1: wide.a2, a2: wide.a3, a3: wide.a4, a4: wide.a5, a5: wide.a6,
                    a6: wide.a7, a7: wide.a8, a8: wide.a9, a9: wide.a10, a10: wide.a11, a11: wide.a0 + 1.0,
                    n0: wide.n1, n1: wide.n2, n2: wide.n3, n3: wide.n4, n4: wide.n5, n5: wide.n6,
                    n6: wide.n7, n7: wide.n8, n8: wide.n9, n9: wide.n10, n10: wide.n11, n11: wide.n0 + step
                };
            }

            export fn copies(steps: i32) -> f32 {
                var wide = Wide {};
                for i in 0..steps {
                    wide = rotate(wide, i);
                }
                return wide.a0 + wide.a5 + wide.a11 + f32(wide.n0 + wide.n5 + wide.n11);
            }
            """;

    private final Loop copies;

    // Not final, so that javac cannot fold it into the Java loop as a constant.
    private int steps = STEPS;

    /// Loads the script.
    public WideStructBenchmark() {
        copies = Scripts.loaded(Engine.create(), "wide", SCRIPT).function("wide", "copies", Loop.class);
    }

    /// The script loop.
    @Benchmark
    public float script() {
        return copies.run(steps);
    }

    /// The same loop in Java.
    @Benchmark
    public float java() {
        var wide = new Wide(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
        for (var i = 0; i < steps; i++) {
            wide = rotate(wide, i);
        }
        return wide.a0() + wide.a5() + wide.a11() + (wide.n0() + wide.n5() + wide.n11());
    }

    private static Wide rotate(Wide wide, int step) {
        return new Wide(
                wide.a1(),
                wide.a2(),
                wide.a3(),
                wide.a4(),
                wide.a5(),
                wide.a6(),
                wide.a7(),
                wide.a8(),
                wide.a9(),
                wide.a10(),
                wide.a11(),
                wide.a0() + 1.0f,
                wide.n1(),
                wide.n2(),
                wide.n3(),
                wide.n4(),
                wide.n5(),
                wide.n6(),
                wide.n7(),
                wide.n8(),
                wide.n9(),
                wide.n10(),
                wide.n11(),
                wide.n0() + step);
    }

    /// The signature of the script function.
    @FunctionalInterface
    public interface Loop {
        float run(int steps);
    }

    /// The struct of the script as a Java record.
    ///
    /// @param a0 a `float` component
    /// @param a1 a `float` component
    /// @param a2 a `float` component
    /// @param a3 a `float` component
    /// @param a4 a `float` component
    /// @param a5 a `float` component
    /// @param a6 a `float` component
    /// @param a7 a `float` component
    /// @param a8 a `float` component
    /// @param a9 a `float` component
    /// @param a10 a `float` component
    /// @param a11 a `float` component
    /// @param n0 an `int` component
    /// @param n1 an `int` component
    /// @param n2 an `int` component
    /// @param n3 an `int` component
    /// @param n4 an `int` component
    /// @param n5 an `int` component
    /// @param n6 an `int` component
    /// @param n7 an `int` component
    /// @param n8 an `int` component
    /// @param n9 an `int` component
    /// @param n10 an `int` component
    /// @param n11 an `int` component
    public record Wide(
            float a0,
            float a1,
            float a2,
            float a3,
            float a4,
            float a5,
            float a6,
            float a7,
            float a8,
            float a9,
            float a10,
            float a11,
            int n0,
            int n1,
            int n2,
            int n3,
            int n4,
            int n5,
            int n6,
            int n7,
            int n8,
            int n9,
            int n10,
            int n11) {}
}
