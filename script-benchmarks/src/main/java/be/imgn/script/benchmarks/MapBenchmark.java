package be.imgn.script.benchmarks;

import be.imgn.script.Engine;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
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

/// Maps of 1,000 entries, each against the `java.util` map a game developer would write:
///
/// - **lookupInt**, **lookupString**, **lookupStruct**: `map.get(k)` matched for each of the 1,000 keys, of type `i32`,
///   `string` and a struct of two `i32`s, against a `HashMap` with `Integer`, `String` and record keys; the lookup's
///   `string`s are other instances than the map's keys, in both languages;
/// - **insert**: a `Map<i32, f32>` of 1,000 entries built from `[:]`, against a `LinkedHashMap<Integer, Float>`, which
///   keeps the insertion order as the script's map does.
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
public class MapBenchmark {

    private static final int COUNT = 1_000;

    private static final int ROW = 40;

    private static final String SCRIPT = """
            struct Cell { x: i32, y: i32 }

            var ints = makeInts();
            var strings = makeStrings();
            var names = makeNames();
            var cells = makeCells();

            fn makeInts() -> Map<i32, i32> {
                var made: Map<i32, i32> = [:];
                for i in 0..1000 {
                    made[i] = i;
                }
                return made;
            }

            fn makeStrings() -> Map<string, i32> {
                var made: Map<string, i32> = [:];
                for i in 0..1000 {
                    made["item${i}"] = i;
                }
                return made;
            }

            fn makeNames() -> Array<string> {
                var made: List<string> = [];
                for i in 0..1000 {
                    made.add("item${i}");
                }
                return made.toArray();
            }

            fn makeCells() -> Map<Cell, i32> {
                var made: Map<Cell, i32> = [:];
                for i in 0..1000 {
                    made[Cell { x: i % 40, y: i / 40 }] = i;
                }
                return made;
            }

            export fn lookupInt(count: i32) -> i32 {
                var total = 0;
                for i in 0..count {
                    total += match ints.get(i) { Some(value) => value, None => 0 };
                }
                return total;
            }

            export fn lookupString() -> i32 {
                var total = 0;
                for name in names {
                    total += match strings.get(name) { Some(value) => value, None => 0 };
                }
                return total;
            }

            export fn lookupStruct(count: i32) -> i32 {
                var total = 0;
                for i in 0..count {
                    total += match cells.get(Cell { x: i % 40, y: i / 40 }) { Some(value) => value, None => 0 };
                }
                return total;
            }

            export fn insert(count: i32) -> f32 {
                var built: Map<i32, f32> = [:];
                for i in 0..count {
                    built[i] = f32(i);
                }
                return built[count - 1] + f32(built.length);
            }
            """;

    private final Count lookupInt;

    private final Total lookupString;

    private final Count lookupStruct;

    private final Insert insert;

    private final Map<Integer, Integer> ints = new HashMap<>();

    private final Map<String, Integer> strings = new HashMap<>();

    private final String[] names = new String[COUNT];

    private final Map<Cell, Integer> cells = new HashMap<>();

    // Not final, so that the JIT cannot fold it into the loops as a constant.
    private int count = COUNT;

    /// Loads the script and fills the Java maps as the script's.
    public MapBenchmark() {
        var vm = Scripts.loaded(Engine.create(), "maps", SCRIPT);
        lookupInt = vm.function("maps", "lookupInt", Count.class);
        lookupString = vm.function("maps", "lookupString", Total.class);
        lookupStruct = vm.function("maps", "lookupStruct", Count.class);
        insert = vm.function("maps", "insert", Insert.class);
        for (var i = 0; i < COUNT; i++) {
            ints.put(i, i);
            strings.put(name(i), i);
            names[i] = name(i);
            cells.put(new Cell(i % ROW, i / ROW), i);
        }
    }

    private static String name(int i) {
        return "item" + i;
    }

    /// The script's lookups of `i32` keys.
    @Benchmark
    public int scriptLookupInt() {
        return lookupInt.run(count);
    }

    /// The same lookups in a `HashMap<Integer, Integer>`.
    @Benchmark
    public int javaLookupInt() {
        var total = 0;
        for (var i = 0; i < count; i++) {
            var value = ints.get(i);
            total += value != null ? value : 0;
        }
        return total;
    }

    /// The script's lookups of `string` keys.
    @Benchmark
    public int scriptLookupString() {
        return lookupString.total();
    }

    /// The same lookups in a `HashMap<String, Integer>`.
    @Benchmark
    public int javaLookupString() {
        var total = 0;
        for (var name : names) {
            var value = strings.get(name);
            total += value != null ? value : 0;
        }
        return total;
    }

    /// The script's lookups of struct keys.
    @Benchmark
    public int scriptLookupStruct() {
        return lookupStruct.run(count);
    }

    /// The same lookups in a `HashMap` with a record key.
    @Benchmark
    public int javaLookupStruct() {
        var total = 0;
        for (var i = 0; i < count; i++) {
            var value = cells.get(new Cell(i % ROW, i / ROW));
            total += value != null ? value : 0;
        }
        return total;
    }

    /// The script's map of 1,000 entries built from `[:]`.
    @Benchmark
    public float scriptInsert() {
        return insert.build(count);
    }

    /// The same map built as a `LinkedHashMap<Integer, Float>`.
    @Benchmark
    public float javaInsert() {
        var built = new LinkedHashMap<Integer, Float>();
        for (var i = 0; i < count; i++) {
            built.put(i, (float) i);
        }
        return built.getOrDefault(count - 1, 0.0f) + built.size();
    }

    /// A cell of a grid, the record key of `lookupStruct`.
    ///
    /// @param x the column
    /// @param y the row
    public record Cell(int x, int y) {}

    /// The signature of the script functions that loop over `count` keys.
    @FunctionalInterface
    public interface Count {
        int run(int count);
    }

    /// The signature of the script function that loops over its own keys.
    @FunctionalInterface
    public interface Total {
        int total();
    }

    /// The signature of the script function that builds a map.
    @FunctionalInterface
    public interface Insert {
        float build(int count);
    }
}
