package be.imgn.script.benchmarks;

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

/// The shapes of code that metering changes most (milestone 8 design 4.4, 17.2), each one call of an exported
/// function, to compare a metered engine with an unmetered one (`-Dscript.metered=true`, [Scripts#builder()]):
///
/// - **fib**: `fib(20)`, 21,891 calls of a recursive function, each checking the meter at its entry;
/// - **while over locals** and **while reading a list**: 1,000 iterations of a `while` loop, which counts its
///   chunk in a local;
/// - **range sum**: a range loop over a list of 1,000;
/// - **search**: a range loop over the same list that returns at its fourth element;
/// - **helper loop**: a range loop of 1,000 calling a helper that calls a helper, both folded into the loop;
/// - **heavy arms**: a loop of 1,000 matching a command, each arm calling two helpers, which makes it a heavy
///   branch charged at its head;
/// - **clear and refill**: a list cleared, then refilled with 100 elements.
///
/// Calls across modules are measured by [ModuleBenchmark].
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
public class LimitsBenchmark {

    private static final int LENGTH = 1000;

    private static final int FIB_ARGUMENT = 20;

    private static final String SCRIPT = """
            fn fib(n: i32) -> i32 {
                if n < 2 {
                    return n;
                }
                return fib(n - 1) + fib(n - 2);
            }

            export fn runFib(n: i32) -> i32 {
                return fib(n);
            }

            var data: List<i32> = [];

            export fn fill(n: i32) -> i32 {
                data = List.filled(n, 0);
                for i in 0..n {
                    data[i] = i * 7;
                }
                return data.length;
            }

            export fn whileLocals(n: i32) -> i32 {
                var hash = 1;
                var i = 0;
                while i < n {
                    hash = math.wrappingAdd(math.wrappingMul(hash, 31), i);
                    i += 1;
                }
                return hash;
            }

            export fn whileSum(n: i32) -> i32 {
                var sum = 0;
                var i = 0;
                while i < data.length {
                    sum += data[i];
                    i += 1;
                }
                return sum;
            }

            export fn rangeSum(n: i32) -> i32 {
                var sum = 0;
                for i in 0..n {
                    sum += data[i];
                }
                return sum;
            }

            export fn search(n: i32) -> i32 {
                for i in 0..n {
                    if data[i] == 21 {
                        return i;
                    }
                }
                return -1;
            }

            fn square(x: i32) -> i32 {
                return x * x + 1;
            }

            fn middle(x: i32) -> i32 {
                return square(x) + square(x + 1);
            }

            export fn helperLoop(n: i32) -> i32 {
                var sum = 0;
                for i in 0..n {
                    sum += middle(i);
                }
                return sum;
            }

            enum Command {
                Move(i32),
                Turn(i32),
                Wait,
                Fire(i32),
            }

            fn mix(a: i32, b: i32) -> i32 {
                return a * 31 + b;
            }

            fn clamp(value: i32, low: i32, high: i32) -> i32 {
                if value < low {
                    return low;
                }
                if value > high {
                    return high;
                }
                return value;
            }

            export fn heavyArms(n: i32) -> i32 {
                var x = 0;
                var heading = 0;
                var shots = 0;
                for i in 0..n {
                    let command = match i % 4 {
                        0 => Command.Move(i),
                        1 => Command.Turn(i),
                        2 => Command.Wait,
                        _ => Command.Fire(i),
                    };
                    match command {
                        Command.Move(distance) => {
                            x = clamp(mix(x, distance), -1000, 1000);
                        }
                        Command.Turn(angle) => {
                            heading = clamp(mix(heading, angle), 0, 360);
                        }
                        Command.Wait => {}
                        Command.Fire(power) => {
                            shots = clamp(mix(shots, power), 0, 100);
                        }
                    }
                }
                return x + heading + shots;
            }

            var scratch: List<i32> = [];

            export fn clearRefill(n: i32) -> i32 {
                scratch.clear();
                for i in 0..100 {
                    scratch.add(i);
                }
                return scratch.length;
            }
            """;

    private final IntUnaryOperator fib;

    private final IntUnaryOperator whileLocals;

    private final IntUnaryOperator whileSum;

    private final IntUnaryOperator rangeSum;

    private final IntUnaryOperator search;

    private final IntUnaryOperator helperLoop;

    private final IntUnaryOperator heavyArms;

    private final IntUnaryOperator clearRefill;

    // Not final, so that the JIT cannot fold it into the loops as a constant.
    private int length = LENGTH;

    /// Loads the script and fills its list.
    public LimitsBenchmark() {
        var vm = Scripts.loaded(Scripts.builder().build(), "limits", SCRIPT);
        var _ = vm.function("limits", "fill", IntUnaryOperator.class).applyAsInt(LENGTH);
        fib = vm.function("limits", "runFib", IntUnaryOperator.class);
        whileLocals = vm.function("limits", "whileLocals", IntUnaryOperator.class);
        whileSum = vm.function("limits", "whileSum", IntUnaryOperator.class);
        rangeSum = vm.function("limits", "rangeSum", IntUnaryOperator.class);
        search = vm.function("limits", "search", IntUnaryOperator.class);
        helperLoop = vm.function("limits", "helperLoop", IntUnaryOperator.class);
        heavyArms = vm.function("limits", "heavyArms", IntUnaryOperator.class);
        clearRefill = vm.function("limits", "clearRefill", IntUnaryOperator.class);
    }

    /// `fib(20)`: 21,891 calls of a recursive function.
    @Benchmark
    public int scriptFib() {
        return fib.applyAsInt(FIB_ARGUMENT);
    }

    /// A `while` loop over locals.
    @Benchmark
    public int scriptWhileLocals() {
        return whileLocals.applyAsInt(length);
    }

    /// A `while` loop reading a list.
    @Benchmark
    public int scriptWhileSum() {
        return whileSum.applyAsInt(length);
    }

    /// A range loop reading a list.
    @Benchmark
    public int scriptRangeSum() {
        return rangeSum.applyAsInt(length);
    }

    /// A range loop returning at its fourth iteration.
    @Benchmark
    public int scriptSearch() {
        return search.applyAsInt(length);
    }

    /// A range loop calling helpers.
    @Benchmark
    public int scriptHelperLoop() {
        return helperLoop.applyAsInt(length);
    }

    /// A loop matching commands whose arms are heavy branches.
    @Benchmark
    public int scriptHeavyArms() {
        return heavyArms.applyAsInt(length);
    }

    /// A list cleared and refilled.
    @Benchmark
    public int scriptClearRefill() {
        return clearRefill.applyAsInt(length);
    }
}
