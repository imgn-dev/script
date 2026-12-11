package be.imgn.script.benchmarks;

import java.util.ArrayList;
import java.util.List;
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

/// A frame function that shares a module variable's list of 10,000 `f32`s and then changes it, which copies nothing
/// when every sharing has ended before the change: it reads the list into a `let` whose last mention comes first,
/// passes the list to a function (a protected argument), then adds one element and removes one with `swapRemove`, at
/// a steady capacity. Against the same on a Java `ArrayList<Float>` field.
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
public class CopyOnWriteBenchmark {

    private static final int COUNT = 10_000;

    private static final float ADDED = 1.0f;

    private static final String SCRIPT = """
            var items = makeItems();

            fn makeItems() -> List<f32> {
                var made: List<f32> = [];
                for i in 0..10000 {
                    made.add(f32(i));
                }
                return made;
            }

            fn ends(values: List<f32>) -> f32 {
                return values[0] + values[values.length - 1];
            }

            export fn frame() -> f32 {
                let snapshot = items;
                let count = snapshot.length;
                let sum = ends(items);
                items.add(1.0);
                items.swapRemove(0);
                return sum + f32(count);
            }
            """;

    private final Frame frame;

    private final List<Float> items = new ArrayList<>();

    /// Loads the script and fills the Java list as the script's.
    public CopyOnWriteBenchmark() {
        frame = Scripts.exportedFunction("copies", SCRIPT, "frame", Frame.class);
        for (var i = 0; i < COUNT; i++) {
            items.add((float) i);
        }
    }

    /// The script's frame function.
    @Benchmark
    public float script() {
        return frame.run();
    }

    /// The same frame on a Java `ArrayList<Float>` field.
    @Benchmark
    public float java() {
        var snapshot = items;
        var count = snapshot.size();
        var sum = ends(items);
        items.add(ADDED);
        var last = items.removeLast();
        items.set(0, last);
        return sum + count;
    }

    private static float ends(List<Float> values) {
        return values.getFirst() + values.getLast();
    }

    /// The signature of the script's frame function.
    @FunctionalInterface
    public interface Frame {
        float run();
    }
}
