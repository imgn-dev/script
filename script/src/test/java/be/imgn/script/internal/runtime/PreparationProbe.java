package be.imgn.script.internal.runtime;

import be.imgn.script.Engine;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.Vm;
import java.io.IOException;
import java.lang.invoke.MethodHandleProxies;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;
import java.util.function.IntUnaryOperator;
import java.util.function.LongSupplier;
import java.util.function.LongUnaryOperator;

/// Runs in a JVM of its own, started by [PreparationTest], and writes what the first calls of each kind of host
/// path cost after `Vm.prepare()` and the handles' own preparation (design 5.20): a fresh JVM, so that no earlier
/// test linked or customized anything the probe measures.
///
/// For each kind it writes a line `name=classes,first,second,later,steady`: the classes the JVM loaded during the
/// first call (counted by `ClassLoadingMXBean.getTotalLoadedClassCount`, hidden classes included), the bytes the
/// thread allocated in the first call and in the second (`com.sun.management.ThreadMXBean.getThreadAllocatedBytes`),
/// the classes loaded during the [#LATER_CALLS] calls after them, in which the JDK compiles a form of its own for
/// what each handle calls at its 128th call, and the classes loaded during [#LATER_CALLS] more. The kinds are
/// [#KINDS]: an entry point of `i32`s, one taking and returning a struct as its record, one converting a
/// `List<i32>` from a Java array, a raise of an event of an `i32` to two handlers and one of a struct's record, a
/// typed snippet handle, a tick resuming a coroutine, a function whose code calls a host function and another
/// module's function and writes a module variable, and two functions whose first call takes a branch their earlier
/// calls did not: one calling a method of a type opened through a lookup, reached through another, and one calling
/// `math.mulDivRound`. The line [#CONTROL] measures a proxy of a new interface over a
/// handle called for the first time without preparation, which must load classes: the check that the counter sees
/// the classes the JDK generates.
public final class PreparationProbe {

    static final String FUNCTION = "function";
    static final String RECORD_FUNCTION = "recordFunction";
    static final String CONVERTING_FUNCTION = "convertingFunction";
    static final String EVENT = "event";
    static final String RECORD_EVENT = "recordEvent";
    static final String SNIPPET = "snippet";
    static final String TICK = "tick";
    static final String LINKING_FUNCTION = "linkingFunction";
    static final String LOOKUP_FUNCTION = "lookupFunction";
    static final String MATH_FUNCTION = "mathFunction";
    static final String CONTROL = "control";

    /// The kinds whose first call allocates no more than their second: those whose code links nothing, and those
    /// whose generated code `Vm.prepare()` or the handle linked ahead (a struct's constants, the calls of a
    /// dispatch, a snippet's constants, calls into the host, other modules and types opened through a lookup, a
    /// runtime class first named).
    static final List<String> LINKED_KINDS = List.of(
            FUNCTION,
            RECORD_FUNCTION,
            EVENT,
            RECORD_EVENT,
            SNIPPET,
            TICK,
            LINKING_FUNCTION,
            LOOKUP_FUNCTION,
            MATH_FUNCTION);

    /// The kinds whose first call fills the VM's cache of the shapes of converted collections.
    static final List<String> CACHING_KINDS = List.of(CONVERTING_FUNCTION);

    /// The names of the lines, in order.
    static final List<String> KINDS = List.of(
            FUNCTION,
            RECORD_FUNCTION,
            CONVERTING_FUNCTION,
            EVENT,
            RECORD_EVENT,
            SNIPPET,
            TICK,
            LINKING_FUNCTION,
            LOOKUP_FUNCTION,
            MATH_FUNCTION,
            CONTROL);

    /// The calls of each kind after its first two, in which the JDK customizes what the handles call; then as many.
    static final int LATER_CALLS = 1000;

    /// The calls that warm up the counters before anything is measured.
    private static final int COUNTER_WARM_UP = 10_000;

    /// The sum of the results of the calls, which gives them a use.
    private static int sunk;

    private static final String LIBRARY = """
            export fn inc(n: i32) -> i32 { return n + 1; }
            """;

    /// Code whose first runs link nothing: arithmetic on parameters and locals, a struct built and returned, the
    /// length of a converted list, handlers whose only use of the VM is on a branch they never take, and a
    /// coroutine that waits for the next tick in a loop; `step`, which links a host function, another module's
    /// function and a module variable at its first call; and `lucky` and `scaled`, which the initialiser calls on
    /// a branch that returns at once, whose other branch calls a method of a type opened through a lookup reached
    /// through another, and `math.mulDivRound`, the first use of its class.
    private static final String MODULE = """
            import lib;
            var total = 0;
            export fn add(n: i32) -> i32 { return n * 3 + 1; }
            export fn moved(spot: ProbeSpot) -> ProbeSpot { return ProbeSpot { x: spot.x + 1.0, y: spot.y }; }
            export fn counted(values: List<i32>) -> i32 { return values.length; }
            export fn step(n: i32) -> i32 {
                total += probe.twice(n) + lib.inc(n);
                return total;
            }
            on probe.ticked(n) { if n < 0 { print(n); } }
            on probe.ticked(n) { if n < -1 { print(n); } }
            on probe.placed(spot) { if spot.x < -1.0 { print(spot.x); } }
            coroutine fn pulse() {
                var beats = 0;
                while true {
                    beats += 1;
                    wait next;
                }
            }
            export fn launch() { start pulse(); }
            export fn lucky(n: i64) -> i64 {
                if n < 0i64 { return 0i64; }
                return probe.cast().random().nextLong(10i64) + n;
            }
            export fn scaled(n: i64) -> i64 {
                if n < 0i64 { return 0i64; }
                return math.mulDivRound(n, 3i64, 2i64);
            }
            print(lucky(-1i64) + scaled(-1i64));
            """;

    private PreparationProbe() {}

    public static void main(String[] arguments) throws IOException {
        var allocated = allocatedBytesCounter();
        var classes = loadedClassesCounter();
        var thread = Thread.currentThread().threadId();
        for (var call = 0; call < COUNTER_WARM_UP; call++) {
            var _ = allocated.applyAsLong(thread) + classes.getAsLong();
        }
        var vm = Engine.builder()
                .lookup(MethodHandles.lookup())
                .declareClass(Cast.class)
                .declareClass(Dice.class)
                .defineFunction("probe.cast", Casting.class, () -> new Cast(3))
                .declareStruct(ProbeSpot.class)
                .declareEvent("probe.ticked", ScriptType.I32)
                .declareEvent("probe.placed", ScriptType.of(ProbeSpot.class))
                .defineFunction("probe.twice", IntUnaryOperator.class, n -> 2 * n)
                .build()
                .newVm(_ -> {});
        vm.load(Source.of("lib.script", LIBRARY));
        vm.load(Source.of("game.script", MODULE));
        vm.call("game", "launch");
        var kinds = kindsOf(vm);
        vm.prepare();
        var lines = new ArrayList<String>();
        for (var kind : kinds.entrySet()) {
            var call = kind.getValue();
            var classesBefore = classes.getAsLong();
            var before = allocated.applyAsLong(thread);
            call.run();
            var first = allocated.applyAsLong(thread) - before;
            var firstClasses = classes.getAsLong() - classesBefore;
            before = allocated.applyAsLong(thread);
            call.run();
            var second = allocated.applyAsLong(thread) - before;
            classesBefore = classes.getAsLong();
            for (var later = 0; later < LATER_CALLS; later++) {
                call.run();
            }
            var laterClasses = classes.getAsLong() - classesBefore;
            classesBefore = classes.getAsLong();
            for (var steady = 0; steady < LATER_CALLS; steady++) {
                call.run();
            }
            var steadyClasses = classes.getAsLong() - classesBefore;
            lines.add(String.format(
                    Locale.ROOT,
                    "%s=%d,%d,%d,%d,%d",
                    kind.getKey(),
                    firstClasses,
                    first,
                    second,
                    laterClasses,
                    steadyClasses));
        }
        var control = control();
        var classesBefore = classes.getAsLong();
        var _ = control.getAsLong();
        lines.add(String.format(Locale.ROOT, "%s=%d,0,0,0,0", CONTROL, classes.getAsLong() - classesBefore));
        // Written so that the results of the calls have a use.
        lines.add("sum=" + sunk);
        Files.write(Path.of(arguments[0]), lines);
    }

    /// Returns the first call of each kind, by name, in the order of [#KINDS], but the control: the handles are
    /// taken now, before `Vm.prepare()`, as a host takes them after loading.
    private static Map<String, Runnable> kindsOf(Vm vm) {
        var add = vm.function("game", "add", IntUnaryOperator.class);
        var moved = vm.function("game", "moved", Moved.class);
        var counted = vm.function("game", "counted", Counted.class);
        var ticked = vm.event("probe.ticked", IntConsumer.class);
        var placed = vm.event("probe.placed", Placed.class);
        var snippet = vm.snippet("6 * 7", IntSupplier.class);
        var step = vm.function("game", "step", Step.class);
        var lucky = vm.function("game", "lucky", LongUnaryOperator.class);
        var scaled = vm.function("game", "scaled", LongUnaryOperator.class);
        var spot = new ProbeSpot(1, 2);
        var values = new int[] {1, 2, 3};
        var kinds = new LinkedHashMap<String, Runnable>();
        kinds.put(FUNCTION, () -> sink(add.applyAsInt(4)));
        kinds.put(RECORD_FUNCTION, () -> sink((int) moved.moved(spot).x()));
        kinds.put(CONVERTING_FUNCTION, () -> sink(counted.counted(values)));
        kinds.put(EVENT, () -> ticked.accept(5));
        kinds.put(RECORD_EVENT, () -> placed.placed(spot));
        kinds.put(SNIPPET, () -> sink(snippet.getAsInt()));
        kinds.put(TICK, () -> vm.advance(1));
        kinds.put(LINKING_FUNCTION, () -> sink(step.step(3)));
        kinds.put(LOOKUP_FUNCTION, () -> sink((int) lucky.applyAsLong(4)));
        kinds.put(MATH_FUNCTION, () -> sink((int) scaled.applyAsLong(4)));
        return kinds;
    }

    /// Returns a proxy of an interface no code has used, over a handle of a type no code has called: its first
    /// call links an invoker of that type, as an unprepared handle's would.
    private static LongSupplier control() {
        var handle = MethodHandles.dropArguments(
                MethodHandles.constant(long.class, 7L), 0, List.of(double.class, char.class, short.class));
        var proxy = MethodHandleProxies.asInterfaceInstance(Control.class, handle);
        return () -> proxy.control(0.5, 'c', (short) 1);
    }

    private static void sink(int value) {
        sunk += value;
    }

    /// Returns `getThreadAllocatedBytes(long)` of the platform's `com.sun.management.ThreadMXBean`, found
    /// reflectively since the tests' module reads neither `java.management` nor `jdk.management`.
    private static LongUnaryOperator allocatedBytesCounter() {
        try {
            var bean = Class.forName("java.lang.management.ManagementFactory")
                    .getMethod("getThreadMXBean")
                    .invoke(null);
            var handle = MethodHandles.publicLookup()
                    .findVirtual(
                            Class.forName("com.sun.management.ThreadMXBean"),
                            "getThreadAllocatedBytes",
                            MethodType.methodType(long.class, long.class))
                    .bindTo(bean);
            return MethodHandleProxies.asInterfaceInstance(LongUnaryOperator.class, handle);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("the JVM cannot measure allocation per thread", exception);
        }
    }

    /// Returns `getTotalLoadedClassCount()` of the platform's `ClassLoadingMXBean`, found reflectively.
    private static LongSupplier loadedClassesCounter() {
        try {
            var managementFactory = Class.forName("java.lang.management.ManagementFactory");
            var bean = managementFactory.getMethod("getClassLoadingMXBean").invoke(null);
            var handle = MethodHandles.publicLookup()
                    .findVirtual(
                            Class.forName("java.lang.management.ClassLoadingMXBean"),
                            "getTotalLoadedClassCount",
                            MethodType.methodType(long.class))
                    .bindTo(bean);
            return MethodHandleProxies.asInterfaceInstance(LongSupplier.class, handle);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("the JVM cannot count its classes", exception);
        }
    }

    /// The host interface of `moved`.
    public interface Moved {
        ProbeSpot moved(ProbeSpot spot);
    }

    /// The host interface of `counted`, which converts its argument.
    public interface Counted {
        int counted(int[] values);
    }

    /// The host interface of `probe.placed`.
    public interface Placed {
        void placed(ProbeSpot spot);
    }

    /// The host interface of `step`.
    public interface Step {
        int step(int n);
    }

    /// The host interface of `probe.cast`, which scripts reach through the lookup.
    interface Casting {
        Cast cast();
    }

    /// A type scripts reach through the lookup, whose method returns another.
    ///
    /// @param seed what its dice draw from
    record Cast(int seed) {

        /// Returns the dice of this cast.
        public Dice random() {
            return new Dice(seed);
        }
    }

    /// A type scripts reach through the lookup, through [Cast].
    ///
    /// @param seed what it draws from
    record Dice(int seed) {

        /// Returns a number from 0 to `bound`, excluded.
        public long nextLong(long bound) {
            return seed % bound;
        }
    }

    /// The interface of the control.
    public interface Control {
        long control(double first, char second, short third);
    }
}
