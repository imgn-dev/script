package be.imgn.script.internal.codegen;

import be.imgn.script.Engine;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.testsuite.fixtures.Position;
import java.io.IOException;
import java.lang.invoke.MethodHandleProxies;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Locale;
import java.util.function.IntConsumer;
import java.util.function.IntUnaryOperator;
import java.util.function.LongUnaryOperator;

/// Runs in a JVM of its own, started by [NoAllocationTest], and writes what warmed-up script code allocates on the
/// calling thread, measured with `com.sun.management.ThreadMXBean.getThreadAllocatedBytes` (milestone 4 design 14):
/// a JVM of its own because the module of the tests does not read `jdk.management`, which the class path of the
/// child does, and so that the test can choose the child's options (plan refinement 9).
///
/// It writes to the file its argument names four lines of the form `name=bytes`, each the minimum of [#RUNS]
/// measured runs after [#WARM_UP_CALLS] calls of the same code: [#STEP] for [#MEASURED_CALLS] calls of the
/// exported function `step`, whose struct, sum type, `Option` and `Result` values live in locals and registers;
/// [#CROSSING] for one call of the exported function `keepAll`, which passes [#MEASURED_CALLS] new `vec3`s to
/// [AllocationSink] as [Position]s; [#JAVA] for a Java loop passing as many new [Position]s to the same sink, the
/// reference for the size of a record; and [#COLLECTIONS] for [#MEASURED_CALLS] calls of the exported function
/// `collections`, whose collection code allocates nothing once its lists and maps have their capacity
/// (milestone 5 design 2.5).
public final class AllocationProbe {

    static final String STEP = "step";
    static final String CROSSING = "crossing";
    static final String JAVA = "java";
    static final String COLLECTIONS = "collections";

    /// How many calls of the code each measured run makes.
    static final int MEASURED_CALLS = 100_000;

    private static final int WARM_UP_CALLS = 200_000;

    private static final int RUNS = 3;

    /// The length of the host array `speeds`, which `collections` iterates.
    private static final int SPEEDS = 4;

    /// `step` runs vector arithmetic (`normalized` through `VectorMath` and its registers), returns a struct, builds
    /// and matches a sum type, returns an `Option` and matches it, and matches a mapped call on its `Ok` path; its
    /// result depends on `n`, so that no call can be folded away.
    private static final String MODULE = """
            struct Body { position: vec3, velocity: vec3 }
            enum Move { Walk(vec3), Jump(f32), Rest }
            var gravity = vec3(0.0, -9.8, 0.0);
            fn moved(body: Body, dt: f32) -> Body {
                var next = body;
                next.velocity += gravity * dt;
                next.position = next.position + dt * next.velocity;
                return next;
            }
            fn chosen(n: i32) -> Move {
                return match n % 3 { 0 => Move.Walk(vec3(1.0, 2.0, 2.0)), 1 => Move.Jump(2.0), _ => Move.Rest };
            }
            fn height(move: Move) -> f32 {
                return match move { Move.Walk(to) => to.normalized().y, Move.Jump(h) => h, Move.Rest => 0.0 };
            }
            fn positive(n: i32) -> Option<f32> {
                if n > 0 { return Some(f32(n)); }
                return None;
            }
            export fn step(n: i32) -> f32 {
                let initial = Body { position: vec3(f32(n), 0.0, 0.0), velocity: vec3(1.0, 0.0, 0.0) };
                let body = moved(initial, 0.5);
                let extra = match positive(n % 5) { Some(x) => x, None => 0.0 };
                let level = match Gauge.level("12") { Ok(v) => v, Err(_) => 0 };
                return body.position.x + height(chosen(n)) + extra + f32(level);
            }
            struct Unit { hp: i32, speed: f32, alive: bool }
            enum Order { Hold, Move(f32), Attack { target: i32 } }
            struct Cell { x: i32, y: i32 }
            var units = [Unit { hp: 3, speed: 1.0, alive: true }, Unit { hp: 1, speed: 0.5, alive: false }];
            var orders = [Order.Hold, Order.Move(1.5), Order.Attack { target: 2 }];
            var byId = [1: 10, 2: 20, 3: 30];
            var byName = ["a": 1, "b": 2];
            var byCell = [Cell { x: 1, y: 2 }: 0.5];
            var pool = [1, 2, 3, 4];
            fn total(values: List<Unit>) -> i32 {
                var sum = 0;
                for unit in values { sum += unit.hp; }
                return sum;
            }
            export fn collections(n: i32) -> i32 {
                var sum = units[n % 2].hp;
                units[(n + 1) % 2].hp = n % 7;
                orders[n % 3] = if n % 2 == 0 { Order.Move(f32(n)) } else { Order.Attack { target: n } };
                sum += match orders[(n + 1) % 3] { Order.Attack { target } => target, Order.Move(x) => i32(x), _ => 0 };
                for var unit in units { unit.alive = unit.hp > 0; sum += total(units); }
                for var a in units { for b in units { a.speed += b.speed * 0.5; } }
                for unit in units { sum += unit.hp; }
                for i, cell in pool { sum += cell * i; }
                for var speed in speeds { speed *= 0.5; }
                sum += match units.get(n % 3) { Some(unit) => unit.hp, None => 0 };
                sum += match byId.get(n % 4) { Some(v) => v, None => 0 } + byName["a"];
                byId[1 + n % 3] += 1;
                byName["b"] = n;
                byCell[Cell { x: 1, y: 2 }] += 1.0;
                if byCell.contains(Cell { x: n, y: 2 }) { sum += 1; }
                let last = pool.swapRemove(n % 4);
                pool.add(last);
                return sum;
            }
            export fn keepAll(count: i32) {
                var index = 0;
                while index < count {
                    AllocationSink.keep(vec3(f32(index), 1.0, 2.0));
                    index += 1;
                }
            }
            """;

    private AllocationProbe() {}

    public static void main(String[] arguments) throws IOException {
        var vm = Engine.builder()
                .mapRecord(Position.class, "vec3")
                .declareClass(AllocationSink.class)
                .declareClass(Gauge.class, gauge -> gauge.mapException("level", NumberFormatException.class))
                .declareHostArray("speeds", ScriptType.F32)
                .build()
                .newVm(_ -> {});
        vm.hostArray("speeds").bind(SPEEDS, new float[SPEEDS]);
        vm.load(Source.of("allocation.script", MODULE));
        var step = vm.function("allocation", "step", Step.class);
        var keepAll = vm.function("allocation", "keepAll", IntConsumer.class);
        var collections = vm.function("allocation", "collections", IntUnaryOperator.class);
        var allocated = allocatedBytesCounter();
        var thread = Thread.currentThread().threadId();

        var sum = 0f;
        for (var call = 0; call < WARM_UP_CALLS; call++) {
            sum += step.apply(call);
            keepAll.accept(1);
            sum += collections.applyAsInt(call);
            keepInJava(1);
        }
        var stepBytes = Long.MAX_VALUE;
        var crossingBytes = Long.MAX_VALUE;
        var javaBytes = Long.MAX_VALUE;
        var collectionBytes = Long.MAX_VALUE;
        for (var run = 0; run < RUNS; run++) {
            var before = allocated.applyAsLong(thread);
            for (var call = 0; call < MEASURED_CALLS; call++) {
                sum += step.apply(call);
            }
            var afterSteps = allocated.applyAsLong(thread);
            keepAll.accept(MEASURED_CALLS);
            var afterCrossings = allocated.applyAsLong(thread);
            keepInJava(MEASURED_CALLS);
            var afterJava = allocated.applyAsLong(thread);
            stepBytes = Math.min(stepBytes, afterSteps - before);
            crossingBytes = Math.min(crossingBytes, afterCrossings - afterSteps);
            javaBytes = Math.min(javaBytes, afterJava - afterCrossings);
            var beforeCollections = allocated.applyAsLong(thread);
            for (var call = 0; call < MEASURED_CALLS; call++) {
                sum += collections.applyAsInt(call);
            }
            collectionBytes = Math.min(collectionBytes, allocated.applyAsLong(thread) - beforeCollections);
        }
        var lines = new ArrayList<String>();
        lines.add(line(STEP, stepBytes));
        lines.add(line(CROSSING, crossingBytes));
        lines.add(line(JAVA, javaBytes));
        lines.add(line(COLLECTIONS, collectionBytes));
        // Written so that the results of the calls have a use.
        lines.add(String.format(Locale.ROOT, "sum=%s kept=%s", sum, AllocationSink.kept()));
        Files.write(Path.of(arguments[0]), lines);
    }

    /// Passes `count` new records to the sink, as `keepAll` does.
    private static void keepInJava(int count) {
        for (var index = 0; index < count; index++) {
            AllocationSink.keep(new Position(index, 1, 2));
        }
    }

    private static String line(String name, long bytes) {
        return String.format(Locale.ROOT, "%s=%d", name, bytes);
    }

    /// Returns `getThreadAllocatedBytes(long)` of the platform's `com.sun.management.ThreadMXBean`, found
    /// reflectively since the tests' module reads neither `java.management` nor `jdk.management`, and called
    /// through a method handle, which neither boxes its argument nor its result.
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

    /// The host interface of `step`.
    public interface Step {
        float apply(int n);
    }

    /// The class of the mapped call `step` matches: `level` throws [NumberFormatException], which scripts receive
    /// as an `Err`, for a text that is not a number.
    public static final class Gauge {

        private Gauge() {}

        /// Returns the number `text` holds.
        ///
        /// @param text a number in decimal
        /// @return the number
        public static int level(String text) {
            return Integer.parseInt(text);
        }
    }
}
