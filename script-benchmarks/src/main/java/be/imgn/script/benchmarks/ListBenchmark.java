package be.imgn.script.benchmarks;

import be.imgn.script.Engine;
import java.util.ArrayList;
import java.util.Arrays;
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

/// Lists of structs that change their length, each against a hand-written growable structure of arrays in Java (one
/// `float[]` per field, doubled when full, as the script's list grows):
///
/// - **addStructs**: 10,000 `add`s of a struct of three `f32` fields into a new list; an `ArrayList` of records is
///   reported;
/// - **swapRemove**: removing every other element of a list of 10,000 with `swapRemove`, from the back, then adding
///   elements until it holds 10,000 again, at a steady capacity.
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
public class ListBenchmark {

    private static final int COUNT = 10_000;

    private static final float Y = 1.0f;

    private static final float HEAT = 2.0f;

    private static final String SCRIPT = """
            struct Spark { x: f32, y: f32, heat: f32 }

            var pool = makePool();

            fn makePool() -> List<Spark> {
                var made: List<Spark> = [];
                for i in 0..10000 {
                    made.add(Spark { x: f32(i), y: 1.0, heat: 2.0 });
                }
                return made;
            }

            export fn addStructs(count: i32) -> f32 {
                var sparks: List<Spark> = [];
                for i in 0..count {
                    sparks.add(Spark { x: f32(i), y: 1.0, heat: 2.0 });
                }
                return sparks[sparks.length - 1].x + f32(sparks.length);
            }

            export fn swapRemove(count: i32) -> i32 {
                var i = pool.length;
                while i > 0 {
                    i -= 1;
                    if i % 2 == 0 {
                        pool.swapRemove(i);
                    }
                }
                var next = pool.length;
                while pool.length < count {
                    pool.add(Spark { x: f32(next), y: 1.0, heat: 2.0 });
                    next += 1;
                }
                return pool.length;
            }
            """;

    private final Build addStructs;

    private final Refill swapRemove;

    private final SparkColumns pool = new SparkColumns();

    // Not final, so that the JIT cannot fold it into the loops as a constant.
    private int count = COUNT;

    /// Loads the script and fills the Java pool as the script's.
    public ListBenchmark() {
        var vm = Scripts.loaded(Engine.create(), "lists", SCRIPT);
        addStructs = vm.function("lists", "addStructs", Build.class);
        swapRemove = vm.function("lists", "swapRemove", Refill.class);
        for (var i = 0; i < COUNT; i++) {
            pool.add(i, Y, HEAT);
        }
    }

    /// The script's 10,000 `add`s into a new list.
    @Benchmark
    public float scriptAddStructs() {
        return addStructs.build(count);
    }

    /// The same `add`s into a new growable structure of arrays in Java.
    @Benchmark
    public float javaAddStructs() {
        var sparks = new SparkColumns();
        for (var i = 0; i < count; i++) {
            sparks.add(i, Y, HEAT);
        }
        return sparks.x(sparks.length() - 1) + sparks.length();
    }

    /// The same `add`s into a new `ArrayList` of records in Java, reported.
    @Benchmark
    public float javaAddRecords() {
        var sparks = new ArrayList<Spark>();
        for (var i = 0; i < count; i++) {
            sparks.add(new Spark(i, Y, HEAT));
        }
        return sparks.getLast().x() + sparks.size();
    }

    /// The script's removals of every other element with `swapRemove`, then the refill.
    @Benchmark
    public int scriptSwapRemove() {
        return swapRemove.refill(count);
    }

    /// The same removals and refill on the Java structure of arrays.
    @Benchmark
    public int javaSwapRemove() {
        var i = pool.length();
        while (i > 0) {
            i--;
            if (i % 2 == 0) {
                pool.swapRemove(i);
            }
        }
        var next = pool.length();
        while (pool.length() < count) {
            pool.add(next, Y, HEAT);
            next++;
        }
        return pool.length();
    }

    /// A growable list of sparks as a structure of arrays, written by hand: one `float[]` per field, doubled when
    /// full from a first capacity of 8, as the script's list grows.
    private static final class SparkColumns {

        private static final int FIRST_CAPACITY = 8;

        private float[] xs = new float[0];
        private float[] ys = new float[0];
        private float[] heats = new float[0];
        private int length;

        int length() {
            return length;
        }

        float x(int index) {
            return xs[index];
        }

        void add(float x, float y, float heat) {
            if (length == xs.length) {
                grow();
            }
            xs[length] = x;
            ys[length] = y;
            heats[length] = heat;
            length++;
        }

        void swapRemove(int index) {
            var last = length - 1;
            xs[index] = xs[last];
            ys[index] = ys[last];
            heats[index] = heats[last];
            length = last;
        }

        private void grow() {
            var capacity = Math.max(FIRST_CAPACITY, xs.length * 2);
            xs = Arrays.copyOf(xs, capacity);
            ys = Arrays.copyOf(ys, capacity);
            heats = Arrays.copyOf(heats, capacity);
        }
    }

    /// A spark as a Java record, for the `ArrayList` version.
    ///
    /// @param x its horizontal position
    /// @param y its height
    /// @param heat its heat
    public record Spark(float x, float y, float heat) {}

    /// The signature of the script function that builds a list.
    @FunctionalInterface
    public interface Build {
        float build(int count);
    }

    /// The signature of the script function that empties half the pool and refills it.
    @FunctionalInterface
    public interface Refill {
        int refill(int count);
    }
}
