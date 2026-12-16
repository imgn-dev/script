package be.imgn.script.benchmarks;

import be.imgn.script.Engine;
import be.imgn.script.ScriptType;
import be.imgn.script.Vm;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.IntBinaryOperator;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

/// One raise from the host, through the implementation `vm.event` returns, of an event with two `i32`
/// parameters that ten subscriptions handle, each adding to a module variable:
///
/// - **dispatch**: ten capture-free lambdas, against a Java loop over a `List<IntBinaryOperator>` of ten
///   lambdas whose results it adds to a field;
/// - **dispatchMortal**, reported: ten lambdas that each capture an `i32`, so that each subscription holds a
///   mortal function value, against the same Java loop;
/// - **dispatchMany**, reported: a thousand handlers with empty bodies, of a third event, so that the
///   dispatcher's own cost per handler is not hidden behind the handlers' bodies.
///
/// `scriptDispatchTimed` is `scriptDispatch` in a VM of a timed engine.
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
public class EventBenchmark {

    private static final int LEFT = 3;

    private static final int RIGHT = 4;

    private static final String SCRIPT = """
            var total = 0;

            events.hit.subscribe(fn(a, b) => { total += a; });
            events.hit.subscribe(fn(a, b) => { total += b; });
            events.hit.subscribe(fn(a, b) => { total -= a; });
            events.hit.subscribe(fn(a, b) => { total -= b; });
            events.hit.subscribe(fn(a, b) => { total += a + b; });
            events.hit.subscribe(fn(a, b) => { total -= a + b; });
            events.hit.subscribe(fn(a, b) => { total += a * 2; });
            events.hit.subscribe(fn(a, b) => { total -= a * 2; });
            events.hit.subscribe(fn(a, b) => { total += b * 2; });
            events.hit.subscribe(fn(a, b) => { total -= b * 2; });

            fn subscribeMortal() {
                var index = 0;
                while index < 10 {
                    let weight = index;
                    events.struck.subscribe(fn(a, b) => { total += a * weight - b; });
                    index += 1;
                }
            }

            subscribeMortal();

            fn subscribeMany() {
                var index = 0;
                while index < 1000 {
                    events.many.subscribe(fn(a, b) => {});
                    index += 1;
                }
            }

            subscribeMany();
            """;

    private final Raise dispatch;

    private final Raise dispatchMortal;

    private final Raise dispatchMany;

    private final List<IntBinaryOperator> handlers = List.of(
            (a, b) -> a,
            (a, b) -> b,
            (a, b) -> -a,
            (a, b) -> -b,
            (a, b) -> a + b,
            (a, b) -> -(a + b),
            (a, b) -> a * 2,
            (a, b) -> -(a * 2),
            (a, b) -> b * 2,
            (a, b) -> -(b * 2));

    private int total;

    // Not final, so that the JIT cannot fold the arguments into the handlers as constants.
    private int left = LEFT;

    private int right = RIGHT;

    /// Loads the script, whose initialiser subscribes the handlers.
    public EventBenchmark() {
        var vm = loadedVm(Scripts.builder());
        dispatch = vm.event("hit", Raise.class);
        dispatchMortal = vm.event("struck", Raise.class);
        dispatchMany = vm.event("many", Raise.class);
    }

    /// Returns a new VM of an engine of `builder`, with the three events declared, in which the script is loaded.
    static Vm loadedVm(Engine.Builder builder) {
        var engine = builder.declareEvent("hit", ScriptType.I32, ScriptType.I32)
                .declareEvent("struck", ScriptType.I32, ScriptType.I32)
                .declareEvent("many", ScriptType.I32, ScriptType.I32)
                .build();
        return Scripts.loaded(engine, "handlers", SCRIPT);
    }

    /// The host's raise of the event with ten capture-free handlers.
    @Benchmark
    public void scriptDispatch() {
        dispatch.raise(left, right);
    }

    /// The same raise in a VM of a timed engine (milestone 9 design 4), which switches the module charged at each
    /// handler: a state of its own, so that the other benchmarks' forks build no timed engine.
    @Benchmark
    public void scriptDispatchTimed(TimedDispatch timed) {
        timed.dispatch().raise(left, right);
    }

    /// The host's raise of the event with ten capturing handlers, reported.
    @Benchmark
    public void scriptDispatchMortal() {
        dispatchMortal.raise(left, right);
    }

    /// The host's raise of the event with a thousand empty handlers, reported.
    @Benchmark
    public void scriptDispatchMany() {
        dispatchMany.raise(left, right);
    }

    /// The same ten handlers as Java lambdas, called in a loop.
    @Benchmark
    public int javaDispatch() {
        for (var index = 0; index < handlers.size(); index++) {
            total += handlers.get(index).applyAsInt(left, right);
        }
        return total;
    }

    /// The event with ten capture-free handlers, in a VM of a timed engine.
    @State(Scope.Benchmark)
    public static class TimedDispatch {

        private final Raise dispatch = loadedVm(Scripts.builder().timing(true)).event("hit", Raise.class);

        Raise dispatch() {
            return dispatch;
        }
    }

    /// The host's view of the events: raising one runs its handlers.
    @FunctionalInterface
    public interface Raise {
        void raise(int a, int b);
    }
}
