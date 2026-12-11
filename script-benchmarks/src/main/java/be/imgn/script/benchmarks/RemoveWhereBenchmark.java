package be.imgn.script.benchmarks;

import be.imgn.script.Engine;
import java.util.ArrayList;
import java.util.Arrays;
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

/// `removeWhere` with a lambda inlined into it, on a list of 10,000 structs of three fields, against the same
/// compaction written by hand over Java columns (one array per field), and, reported, `ArrayList.removeIf` over
/// records.
///
/// Each element's `hp` is the round in which it dies. Each call starts a new round, removes the elements whose
/// `hp` is at most the round with `removeWhere(fn(p) => p.hp <= now)`, then adds elements that die two rounds
/// later until the list holds 10,000 again. Every element lives two rounds, so each call removes the older
/// half, 5,000 elements at the front, moves the 5,000 others to the front and adds 5,000, at a steady capacity.
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
public class RemoveWhereBenchmark {

    private static final int COUNT = 10_000;

    private static final int LIFETIME = 2;

    private static final float Y = 1.0f;

    private static final String SCRIPT = """
            struct Unit { hp: i32, x: f32, y: f32 }

            var units = makeUnits();
            var round = 0;

            fn makeUnits() -> List<Unit> {
                var made: List<Unit> = [];
                for i in 0..10000 {
                    made.add(Unit { hp: 1 + i / 5000, x: f32(i), y: 1.0 });
                }
                return made;
            }

            export fn inlined(count: i32) -> i32 {
                round += 1;
                let now = round;
                let removed = units.removeWhere(fn(p) => p.hp <= now);
                var next = units.length;
                while units.length < count {
                    units.add(Unit { hp: now + 2, x: f32(next), y: 1.0 });
                    next += 1;
                }
                return removed;
            }
            """;

    private final IntUnaryOperator inlined;

    private final UnitColumns columns = new UnitColumns();

    private final ArrayList<Unit> records = new ArrayList<>();

    private int columnsRound;

    private int recordsRound;

    // Not final, so that the JIT cannot fold it into the loops as a constant.
    private int count = COUNT;

    /// Loads the script and fills the Java columns and records as the script fills its list.
    public RemoveWhereBenchmark() {
        var vm = Scripts.loaded(Engine.create(), "removal", SCRIPT);
        inlined = vm.function("removal", "inlined", IntUnaryOperator.class);
        for (var i = 0; i < COUNT; i++) {
            var hp = 1 + i / (COUNT / LIFETIME);
            columns.add(hp, i, Y);
            records.add(new Unit(hp, i, Y));
        }
    }

    /// The script's round: `removeWhere` with an inlined lambda, then the refill.
    @Benchmark
    public int scriptInlined() {
        return inlined.applyAsInt(count);
    }

    /// The same round on the Java columns, compacted by hand.
    @Benchmark
    public int javaColumns() {
        columnsRound++;
        var now = columnsRound;
        var removed = columns.removeDeadBy(now);
        var next = columns.length();
        while (columns.length() < count) {
            columns.add(now + LIFETIME, next, Y);
            next++;
        }
        return removed;
    }

    /// The same round on an `ArrayList` of records, with `removeIf`, reported.
    @Benchmark
    public int javaRemoveIf() {
        recordsRound++;
        var now = recordsRound;
        var before = records.size();
        records.removeIf(unit -> unit.hp() <= now);
        var removed = before - records.size();
        var next = records.size();
        while (records.size() < count) {
            records.add(new Unit(now + LIFETIME, next, Y));
            next++;
        }
        return removed;
    }

    /// A growable list of units as a structure of arrays, written by hand: one array per field, doubled when
    /// full.
    private static final class UnitColumns {

        private static final int FIRST_CAPACITY = 8;

        private int[] hps = new int[0];
        private float[] xs = new float[0];
        private float[] ys = new float[0];
        private int length;

        int length() {
            return length;
        }

        void add(int hp, float x, float y) {
            if (length == hps.length) {
                grow();
            }
            hps[length] = hp;
            xs[length] = x;
            ys[length] = y;
            length++;
        }

        /// Removes the units whose `hp` is at most `now`, keeping the others in order, and returns how many it
        /// removed.
        int removeDeadBy(int now) {
            var kept = 0;
            for (var index = 0; index < length; index++) {
                if (hps[index] > now) {
                    hps[kept] = hps[index];
                    xs[kept] = xs[index];
                    ys[kept] = ys[index];
                    kept++;
                }
            }
            var removed = length - kept;
            length = kept;
            return removed;
        }

        private void grow() {
            var capacity = Math.max(FIRST_CAPACITY, hps.length * 2);
            hps = Arrays.copyOf(hps, capacity);
            xs = Arrays.copyOf(xs, capacity);
            ys = Arrays.copyOf(ys, capacity);
        }
    }

    /// A unit as a Java record, for the `ArrayList` version.
    ///
    /// @param hp the round in which it dies
    /// @param x its horizontal position
    /// @param y its height
    public record Unit(int hp, float x, float y) {}
}
