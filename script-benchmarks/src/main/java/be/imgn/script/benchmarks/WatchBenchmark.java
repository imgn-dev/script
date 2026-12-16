package be.imgn.script.benchmarks;

import be.imgn.script.Vm;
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

/// The cost of change notifications (milestone 9 design 3): the call of [CallOverheadBenchmark]'s tiny function in a
/// module that also holds ten `i32` variables and a `List<f32>` of 1,000 elements, which the call never changes,
/// with nothing watched, one `i32` watched, the ten watched, or the list watched. Each outermost call ends by
/// comparing what is watched with what the last delivery saw, and finds it unchanged.
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
public class WatchBenchmark {

    private static final int WATCHED_VARIABLES = 10;

    private static final String SCRIPT = """
            var v0 = 0;
            var v1 = 1;
            var v2 = 2;
            var v3 = 3;
            var v4 = 4;
            var v5 = 5;
            var v6 = 6;
            var v7 = 7;
            var v8 = 8;
            var v9 = 9;
            var samples = List.filled(1000, 0.5);

            export fn add(a: i32, b: i32) -> i32 {
                return a + b;
            }
            """;

    // Not final, so that the JIT cannot fold the arguments into the call as constants.
    private int left = 1;

    private int right = 2;

    /// The call in a VM where nothing is watched.
    @Benchmark
    public int noneWatched(NoneWatched state) {
        return state.function().add(left, right);
    }

    /// The call in a VM where one `i32` variable is watched.
    @Benchmark
    public int unchangedOne(OneWatched state) {
        return state.function().add(left, right);
    }

    /// The call in a VM where ten `i32` variables are watched.
    @Benchmark
    public int unchangedTen(TenWatched state) {
        return state.function().add(left, right);
    }

    /// The call in a VM where the list of 1,000 `f32` is watched.
    @Benchmark
    public int unchangedList(ListWatched state) {
        return state.function().add(left, right);
    }

    /// A VM in which the module is loaded, with its function.
    @State(Scope.Benchmark)
    public static class NoneWatched {

        private final Vm vm = Scripts.loaded(Scripts.builder().build(), "watched", SCRIPT);

        private final CallOverheadBenchmark.Addition function =
                vm.function("watched", "add", CallOverheadBenchmark.Addition.class);

        final Vm vm() {
            return vm;
        }

        final CallOverheadBenchmark.Addition function() {
            return function;
        }
    }

    /// The VM, with `v0` watched.
    @State(Scope.Benchmark)
    public static class OneWatched extends NoneWatched {

        /// Watches `v0`.
        public OneWatched() {
            vm().watch("watched", "v0", () -> {});
        }
    }

    /// The VM, with `v0` to `v9` watched.
    @State(Scope.Benchmark)
    public static class TenWatched extends NoneWatched {

        /// Watches the ten variables.
        public TenWatched() {
            for (var index = 0; index < WATCHED_VARIABLES; index++) {
                vm().watch("watched", "v" + index, () -> {});
            }
        }
    }

    /// The VM, with `samples` watched.
    @State(Scope.Benchmark)
    public static class ListWatched extends NoneWatched {

        /// Watches the list.
        public ListWatched() {
            vm().watch("watched", "samples", () -> {});
        }
    }
}
