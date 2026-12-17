package be.imgn.script.benchmarks;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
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

/// Sorts of 10,000 elements, against the sorts a Java developer would call:
///
/// - **sortBy**: a list of structs of three fields, `id`, `distance` and `angle`, whose distances are
///   pseudo-random, sorted with `sortBy(fn(t) => t.distance)`, then back into the order of their ids with
///   `sortBy(fn(t) => t.id)`, so that each call sorts two unordered lists: one with an `f32` key, one with an
///   `i32` key. Against `ArrayList.sort` of records with `Comparator.comparingDouble` and
///   `Comparator.comparingInt`.
/// - **sortInts**: an `Array<i32>` refilled from pseudo-random numbers, then sorted with `sort()`, against the
///   same refill of an `int[]` and `Arrays.sort`.
///
/// Both languages draw the same numbers from the same linear congruential generator.
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
public class SortBenchmark {

    private static final int COUNT = 10_000;

    private static final int TARGETS_SEED = 12_345;

    private static final int INTS_SEED = 42;

    private static final int MULTIPLIER = 1_664_525;

    private static final int INCREMENT = 1_013_904_223;

    private static final int DROPPED_BITS = 8;

    private static final String SCRIPT = """
            struct Target { id: i32, distance: f32, angle: f32 }

            var targets = makeTargets();
            var shuffled = makeShuffled();
            var values = Array.filled(10000, 0);

            fn makeTargets() -> List<Target> {
                var made: List<Target> = [];
                var seed = 12345;
                for i in 0..10000 {
                    seed = math.wrappingAdd(math.wrappingMul(seed, 1664525), 1013904223);
                    made.add(Target { id: i, distance: f32(seed >>> 8), angle: 0.0 });
                }
                return made;
            }

            fn makeShuffled() -> Array<i32> {
                var made = Array.filled(10000, 0);
                var seed = 42;
                for var value in made {
                    seed = math.wrappingAdd(math.wrappingMul(seed, 1664525), 1013904223);
                    value = seed >>> 8;
                }
                return made;
            }

            export fn sortBy() -> f32 {
                targets.sortBy(fn(t) => t.distance);
                let nearest = targets[0].distance;
                targets.sortBy(fn(t) => t.id);
                return nearest;
            }

            export fn sortInts() -> i32 {
                for i, var value in values {
                    value = shuffled[i];
                }
                values.sort();
                return values[0];
            }
            """;

    private final DistanceSort sortBy;

    private final IntSort sortInts;

    private final ArrayList<Target> targets = new ArrayList<>();

    private final int[] shuffled = new int[COUNT];

    private final int[] values = new int[COUNT];

    /// Loads the script and draws the Java targets and numbers as the script draws its own.
    public SortBenchmark() {
        var vm = Scripts.loaded(Scripts.builder().build(), "sorting", SCRIPT);
        sortBy = vm.function("sorting", "sortBy", DistanceSort.class);
        sortInts = vm.function("sorting", "sortInts", IntSort.class);
        var seed = TARGETS_SEED;
        for (var i = 0; i < COUNT; i++) {
            seed = seed * MULTIPLIER + INCREMENT;
            targets.add(new Target(i, seed >>> DROPPED_BITS, 0.0f));
        }
        seed = INTS_SEED;
        for (var i = 0; i < COUNT; i++) {
            seed = seed * MULTIPLIER + INCREMENT;
            shuffled[i] = seed >>> DROPPED_BITS;
        }
    }

    /// The script's two `sortBy`s.
    @Benchmark
    public float scriptSortBy() {
        return sortBy.sort();
    }

    /// The same two sorts of an `ArrayList` of records.
    @Benchmark
    public float javaSortBy() {
        targets.sort(Comparator.comparingDouble(Target::distance));
        var nearest = targets.getFirst().distance();
        targets.sort(Comparator.comparingInt(Target::id));
        return nearest;
    }

    /// The script's refill and `sort()` of an `Array<i32>`.
    @Benchmark
    public int scriptSortInts() {
        return sortInts.sort();
    }

    /// The same refill and `Arrays.sort` of an `int[]`.
    @Benchmark
    public int javaSortInts() {
        for (var i = 0; i < values.length; i++) {
            values[i] = shuffled[i];
        }
        Arrays.sort(values);
        return values[0];
    }

    /// A target as a Java record.
    ///
    /// @param id its place in the order it was made in
    /// @param distance its distance
    /// @param angle its angle
    public record Target(int id, float distance, float angle) {}

    /// The signature of the script function that sorts the targets twice.
    @FunctionalInterface
    public interface DistanceSort {
        float sort();
    }

    /// The signature of the script function that refills and sorts the numbers.
    @FunctionalInterface
    public interface IntSort {
        int sort();
    }
}
