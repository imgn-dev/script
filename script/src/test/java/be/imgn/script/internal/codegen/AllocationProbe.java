package be.imgn.script.internal.codegen;

import be.imgn.script.Engine;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.Vm;
import be.imgn.script.internal.runtime.FunctionIdentity;
import be.imgn.script.internal.runtime.ProbeSpot;
import be.imgn.script.internal.runtime.support.CaptureLayout;
import be.imgn.script.internal.runtime.support.FunctionSlot;
import be.imgn.script.internal.runtime.support.FunctionValue;
import be.imgn.script.testsuite.ScriptField;
import be.imgn.script.testsuite.fixtures.Position;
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
import java.util.function.IntUnaryOperator;
import java.util.function.LongBinaryOperator;
import java.util.function.LongConsumer;
import java.util.function.LongSupplier;
import java.util.function.LongUnaryOperator;
import org.jspecify.annotations.Nullable;

/// Runs in a JVM of its own, started by [NoAllocationTest], and writes what warmed-up script code allocates on the
/// calling thread, measured with `com.sun.management.ThreadMXBean.getThreadAllocatedBytes` (milestone 4 design 14):
/// a JVM of its own because the module of the tests does not read `jdk.management`, which the class path of the
/// child does, and so that the test can choose the child's options (plan refinement 9).
///
/// It writes to the file its argument names a line of the form `name=bytes` per workload, each the minimum of [#RUNS]
/// measured runs after [#WARM_UP_CALLS] calls of the same code: [#STEP] for [#MEASURED_CALLS] calls of the exported
/// function `step`, whose struct, sum type, `Option` and `Result` values live in locals and registers; [#CROSSING] for
/// one call of the exported function `keepAll`, which passes [#MEASURED_CALLS] new `vec3`s to [AllocationSink] as
/// [Position]s; [#JAVA] for a Java loop passing as many new [Position]s to the same sink, the reference for the size of
/// a record; [#COLLECTIONS] for [#MEASURED_CALLS] calls of the exported function `collections`, whose collection code
/// allocates nothing once its lists and maps have their capacity (milestone 5 design 2.5); [#EVENTS] for
/// [#MEASURED_CALLS] raises from Java of the event `ticked`, which the module handles ten times, then as many raises
/// from the module (milestone 6 design 9.6); [#LAMBDAS], [#MEMBERS] and [#MODULES] for as many calls of the functions
/// of [#FUNCTIONS_MODULE] that bear those names (milestone 6 design 2.2, 4.3 and 6.6); [#SUBSCRIPTIONS] for as many
/// raises from Java of the event `struck`, which has ten subscriptions (design 9.7); [#STORED] for as many calls of
/// `store`, which stores a capturing lambda; [#STORED_IN_JAVA] for as many function values of the same layout made by
/// Java, the reference for what `store` must allocate; and [#WATCHED_INT] and [#WATCHED_LIST] for as many calls of
/// [#WATCHED_MODULE]'s `touch` in a VM that watches its `i32` or its `List<f32>`, which no call changes (milestone 9
/// design 3.3); [#TICKS] for the ticks of a VM of its own in which [#COROUTINES] coroutines of [#COROUTINES_MODULE]
/// wait for the next tick in a loop, a tick per [#COROUTINES] calls (milestone 10 design 4.3); [#I64_BOUNDARY] for as
/// many crossings of the host boundary with `i64` values: calls of declared methods returning `long`, `int` and
/// `float`, of a host function, an exported function, an event, a host variable, a snippet and a host array, all of
/// `long`s; [#TEXTS] for as many calls of `texts`, which takes a string from the host and compares, orders, searches
/// and matches strings without making one, and of `pick`, which returns a string to it; [#FROM_JAVA] for as many
/// calls of `fromJava`, which reads a record a Java method returns, the same at each call; [#METERED] and [#TIMED]
/// for as many calls of [#WATCHED_MODULE]'s `touch` in a metered and in a timed engine; [#RECORD_EVENTS] for as many
/// raises from the host of an event of a struct, with a record built once, and calls of `weigh`, which takes the
/// same record; and [#HOST_VARIABLES] for as many writes and reads of host variables through `setInt`, `getInt`,
/// `setFloat` and `getFloat`, each with a call of a function that changes them (design 5.20).
public final class AllocationProbe {

    static final String STEP = "step";
    static final String CROSSING = "crossing";
    static final String JAVA = "java";
    static final String COLLECTIONS = "collections";
    static final String EVENTS = "events";
    static final String LAMBDAS = "lambdas";
    static final String MEMBERS = "members";
    static final String MODULES = "modules";
    static final String SUBSCRIPTIONS = "subscriptions";
    static final String STORED = "stored";
    static final String STORED_IN_JAVA = "storedInJava";
    static final String WATCHED_INT = "watchedInt";
    static final String WATCHED_LIST = "watchedList";
    static final String TICKS = "ticks";
    static final String I64_BOUNDARY = "i64Boundary";
    static final String TEXTS = "texts";
    static final String FROM_JAVA = "fromJava";
    static final String METERED = "metered";
    static final String TIMED = "timed";
    static final String RECORD_EVENTS = "recordEvents";
    static final String HOST_VARIABLES = "hostVariables";

    /// The names of the lines, in order.
    static final List<String> NAMES = List.of(
            STEP,
            CROSSING,
            JAVA,
            COLLECTIONS,
            EVENTS,
            LAMBDAS,
            MEMBERS,
            MODULES,
            SUBSCRIPTIONS,
            STORED,
            STORED_IN_JAVA,
            WATCHED_INT,
            WATCHED_LIST,
            TICKS,
            I64_BOUNDARY,
            TEXTS,
            FROM_JAVA,
            METERED,
            TIMED,
            RECORD_EVENTS,
            HOST_VARIABLES);

    /// The module of the watched workloads (milestone 9 design 3.3): `touch` reads its variables and changes none, so
    /// that each call compares a watched value that did not change.
    static final String WATCHED_MODULE = """
            var hp = 10;
            var speeds: List<f32> = [0.5, 1.5, 2.5, 3.5, 4.5, 5.5, 6.5, 7.5];
            export fn touch(n: i32) -> i32 { return n + hp + i32(speeds[n % 8]); }
            """;

    /// The coroutines of the tick workload (milestone 10 design 4.3): `launch` starts [#COROUTINES] of them, each
    /// suspended in a loop that waits for the next tick, with a counted local and a loop over a list across its
    /// suspension; a tick resumes each, which reloads, spills and suspends again.
    static final String COROUTINES_MODULE = """
            coroutine fn pulse(n: i32) {
                let items = [n, n + 1];
                var total = 0;
                while true {
                    for item in items {
                        total += item;
                        wait next;
                    }
                }
            }
            export fn launch(count: i32) -> i32 {
                var started = 0;
                while started < count {
                    start pulse(started);
                    started += 1;
                }
                return started;
            }
            """;

    /// The module of the `i64` boundary workload: `cross` calls the declared class [Ledger]'s methods returning
    /// `long`, `int` and `float`, reads and writes its `long` field, calls a host function of `long`s, changes a
    /// `long[]` column of a host array and reads a host variable of type `i64`; the event `hit` takes an `i64`.
    static final String I64_MODULE = """
            var total = 0i64;
            var ledger = new Ledger();
            export fn cross(handle: i64) -> i64 {
                let declared = Ledger.next(handle) + i64(Ledger.count()) + i64(ledger.scale(1.5));
                ledger.balance += declared % 7i64;
                total = ecs.mix(total, declared + ledger.balance);
                handles[0] = handles[0] % 1000i64 + 1i64;
                return total + selected + handles[0];
            }
            on hit(h: i64) { total = ecs.mix(total, h); }
            """;

    /// The coroutines that each tick of the tick workload resumes.
    static final int COROUTINES = 1000;

    /// The module `rules`, which `functions` imports: a call of an exported function and one returning a struct
    /// go through script call sites (milestone 6 design 6.6).
    static final String RULES_MODULE = """
            export struct Hit { amount: i32, critical: bool }
            export fn damage(base: i32, bonus: i32) -> i32 { return base * 2 + bonus; }
            export fn strike(n: i32) -> Hit { return Hit { amount: n, critical: n % 7 == 0 }; }
            """;

    /// The functions of milestone 6 design 2.2, 4.3 and 9.7 whose steady state allocates nothing, and `store`,
    /// which stores a capturing lambda and so allocates its value and capture arrays. `lambdas` passes capturing
    /// lambdas to a helper that calls them (scoped values, one with a counted capture), calls direct lambdas and a
    /// lambda where it is written, and calls through a named value, a capture-free lambda's value, a module
    /// variable and list elements; `members` sorts with `sortBy`, `sortByDescending`, `sort` and
    /// `sortDescending`, searches with `indexWhere`, `find` and `any`, inlined and called by name, and removes
    /// one element with `removeWhere` before adding it back, so the lists keep their capacity; `modules` calls
    /// `rules`; the event `struck` has ten subscriptions: six capturing lambdas with a counted capture, two named
    /// functions and two capture-free lambdas.
    static final String FUNCTIONS_MODULE = """
            import rules;
            struct Drop { value: i32, ttl: i32 }
            var table = [1, 2, 3];
            var drops = [
                Drop { value: 3, ttl: 2 }, Drop { value: 1, ttl: 5 }, Drop { value: 4, ttl: 1 },
                Drop { value: 1, ttl: 3 }, Drop { value: 5, ttl: 9 }, Drop { value: 9, ttl: 2 },
            ];
            var numbers = [5, 3, 8, 1, 9, 2, 7, 4];
            fn twice(x: i32) -> i32 { return x * 2; }
            fn applyTo(f: fn(i32) -> i32, x: i32) -> i32 { return f(x); }
            var stored: fn(i32) -> i32 = twice;
            var operations = [twice, fn(x: i32) => x - 1];
            var kept: fn() -> i32 = fn() => 0;
            export fn lambdas(n: i32) -> i32 {
                let bonus = table;
                let k = n % 5;
                var sum = applyTo(fn(x) => x + bonus[x % 3], n);
                sum += applyTo(fn(x) => x * k, n);
                sum += applyTo(fn(x) => x + 1, n) + applyTo(twice, n);
                let direct = fn(x: i32) => x + k + bonus.length;
                sum += direct(n) + direct(n + 1);
                sum += (fn(x: i32) => x - k)(n);
                let named = twice;
                sum += named(n) + stored(n) + operations[n % 2](n);
                return sum;
            }
            fn expired(drop: Drop) -> bool { return drop.ttl <= 0; }
            fn valueOf(drop: Drop) -> i32 { return drop.value; }
            fn isLarge(x: i32) -> bool { return x > 6; }
            export fn members(n: i32) -> i32 {
                let limit = n % 4;
                drops.sortBy(fn(d) => d.value);
                drops.sortByDescending(valueOf);
                numbers.sort();
                numbers.sortDescending();
                var sum = match drops.indexWhere(fn(d) => d.ttl == limit) { Some(i) => i, None => 0 };
                sum += match numbers.indexWhere(isLarge) { Some(i) => i, None => 0 };
                sum += match drops.find(fn(d) => d.value > limit) { Some(d) => d.value, None => 0 };
                if drops.any(fn(d) => d.ttl > limit) && numbers.any(isLarge) { sum += 1; }
                numbers.removeWhere(fn(x) => x == 5);
                numbers.add(5);
                drops[n % 6].ttl = 0;
                drops.removeWhere(expired);
                drops.add(Drop { value: n % 10, ttl: 2 });
                return sum;
            }
            export fn modules(n: i32) -> i32 {
                return rules.damage(n, 1) + rules.strike(n).amount;
            }
            var hits = 0;
            fn countHit(n: i32) { hits += 1; }
            fn uncountHit(n: i32) { hits -= 1; }
            fn subscribeAll() {
                let weights = table;
                var index = 0;
                while index < 6 {
                    let step = index;
                    events.struck.subscribe(fn(n) => { hits += n % 2 + weights[step % 3] - weights[step % 3]; });
                    index += 1;
                }
                events.struck.subscribe(countHit);
                events.struck.subscribe(uncountHit);
                events.struck.subscribe(fn(n) => { hits += n; });
                events.struck.subscribe(fn(n) => { hits -= n; });
            }
            subscribeAll();
            export fn store(n: i32) -> i32 {
                let weights = table;
                kept = fn() => n + weights.length;
                return kept();
            }
            """;

    /// How many calls of the code each measured run makes.
    static final int MEASURED_CALLS = 100_000;

    /// The seconds of a tick of a 60 Hz game.
    private static final float TICK_SECONDS = 1f / 60;

    private static final int WARM_UP_CALLS = 200_000;

    private static final int RUNS = 3;

    /// The length of the host array `speeds`, which `collections` iterates.
    private static final int SPEEDS = 4;

    /// The sum of the results of the measured calls, which gives them a use.
    private static float results;

    /// The value [#newValuesInJava(int)] made last, kept so that it escapes.
    private static @Nullable FunctionValue keptValue;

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
            var names = ["orc", "elf", "troll"];
            export fn texts(n: i32, given: string) -> i32 {
                let name = names[n % 3];
                var score = name.length + given.length;
                if given == name { score += 7; }
                if name == "orc" { score += 1; }
                if name != "elf" && name < "troll" { score += 2; }
                if name.startsWith("o") || name.endsWith("f") || name.contains("rol") { score += 3; }
                score += match name { "orc" => 4, "elf" => 5, _ => 6 };
                score += match name.indexOf("l") { Some(i) => i, None => 0 };
                return score;
            }
            export fn pick(n: i32) -> string { return names[n % 3]; }
            export fn fromJava(n: i32) -> f32 {
                return match AllocationSink.origin() { Some(at) => at.x + at.z + f32(n), None => 0.0 };
            }
            export fn keepAll(count: i32) {
                var index = 0;
                while index < count {
                    AllocationSink.keep(vec3(f32(index), 1.0, 2.0));
                    index += 1;
                }
            }
            var ticks = 0;
            on ticked(n) { ticks += n; }
            on ticked(n) { ticks -= n; }
            on ticked(n) { ticks += 1; }
            on ticked(n) { ticks -= 1; }
            on ticked(n) { ticks += n % 3; }
            on ticked(n) { ticks -= n % 3; }
            on ticked(n) { ticks += 2; }
            on ticked(n) { ticks -= 2; }
            on ticked(n) { ticks += n; }
            on ticked(n) { ticks -= n; }
            export fn raiseTicks(count: i32) -> i32 {
                var index = 0;
                while index < count {
                    events.ticked.raise(index);
                    index += 1;
                }
                return ticks;
            }
            """;

    private AllocationProbe() {}

    public static void main(String[] arguments) throws IOException {
        var vm = Engine.builder()
                .mapRecord(Position.class, "vec3")
                .declareClass(AllocationSink.class)
                .declareClass(Gauge.class, gauge -> gauge.mapException("level", NumberFormatException.class))
                .declareHostArray("speeds", ScriptType.F32)
                .declareEvent("ticked", ScriptType.I32)
                .declareEvent("struck", ScriptType.I32)
                .build()
                .newVm(_ -> {});
        vm.hostArray("speeds").bind(SPEEDS, new float[SPEEDS]);
        vm.load(Source.of("allocation.script", MODULE));
        vm.load(Source.of("rules.script", RULES_MODULE));
        vm.load(Source.of("functions.script", FUNCTIONS_MODULE));
        var lines = new ArrayList<String>();
        for (var workload : workloadsOf(vm).entrySet()) {
            lines.add(line(workload.getKey(), measure(workload.getValue())));
        }
        // Written so that the results of the calls have a use.
        lines.add(String.format(
                Locale.ROOT, "sum=%s kept=%s value=%s", results, AllocationSink.kept(), keptValue != null));
        Files.write(Path.of(arguments[0]), lines);
    }

    /// Returns the code each line measures, by name, in the order of the lines: each runs its calls `count`
    /// times.
    private static Map<String, IntConsumer> workloadsOf(Vm vm) {
        var step = vm.function("allocation", "step", Step.class);
        var keepAll = vm.function("allocation", "keepAll", IntConsumer.class);
        var collections = vm.function("allocation", "collections", IntUnaryOperator.class);
        var ticked = vm.event("ticked", IntConsumer.class);
        var raiseTicks = vm.function("allocation", "raiseTicks", IntUnaryOperator.class);
        var lambdas = vm.function("functions", "lambdas", IntUnaryOperator.class);
        var members = vm.function("functions", "members", IntUnaryOperator.class);
        var modules = vm.function("functions", "modules", IntUnaryOperator.class);
        var struck = vm.event("struck", IntConsumer.class);
        var store = vm.function("functions", "store", IntUnaryOperator.class);
        var texts = vm.function("allocation", "texts", Texts.class);
        var pick = vm.function("allocation", "pick", Pick.class);
        var fromJava = vm.function("allocation", "fromJava", Step.class);
        var workloads = new LinkedHashMap<String, IntConsumer>();
        workloads.put(STEP, count -> repeat(count, call -> results += step.apply(call)));
        workloads.put(CROSSING, keepAll);
        workloads.put(JAVA, AllocationProbe::keepInJava);
        workloads.put(COLLECTIONS, count -> repeat(count, call -> results += collections.applyAsInt(call)));
        workloads.put(EVENTS, count -> {
            repeat(count, ticked);
            results += raiseTicks.applyAsInt(count);
        });
        workloads.put(LAMBDAS, count -> repeat(count, call -> results += lambdas.applyAsInt(call)));
        workloads.put(MEMBERS, count -> repeat(count, call -> results += members.applyAsInt(call)));
        workloads.put(MODULES, count -> repeat(count, call -> results += modules.applyAsInt(call)));
        workloads.put(SUBSCRIPTIONS, count -> repeat(count, struck));
        workloads.put(STORED, count -> repeat(count, call -> results += store.applyAsInt(call)));
        workloads.put(STORED_IN_JAVA, AllocationProbe::newValuesInJava);
        workloads.put(WATCHED_INT, watchedCalls("hp"));
        workloads.put(WATCHED_LIST, watchedCalls("speeds"));
        workloads.put(TICKS, ticks());
        workloads.put(I64_BOUNDARY, i64Boundary());
        workloads.put(
                TEXTS,
                count -> repeat(count, call -> {
                    results += texts.texts(call, "elf");
                    results += pick.pick(call).length();
                }));
        workloads.put(FROM_JAVA, count -> repeat(count, call -> results += fromJava.apply(call)));
        workloads.put(METERED, touchCalls(Engine.builder().metering(true)));
        workloads.put(TIMED, touchCalls(Engine.builder().timing(true)));
        workloads.put(RECORD_EVENTS, recordEvents());
        workloads.put(HOST_VARIABLES, hostVariables());
        return workloads;
    }

    /// Returns ticks of a VM of its own in which [#COROUTINES] coroutines wait for the next tick in a loop: each run
    /// of `count` calls runs `count / COROUTINES` ticks, so that it resumes `count` coroutines.
    private static IntConsumer ticks() {
        var vm = Engine.builder().build().newVm(_ -> {});
        vm.load(Source.of("ticking.script", COROUTINES_MODULE));
        var launch = vm.function("ticking", "launch", IntUnaryOperator.class);
        results += launch.applyAsInt(COROUTINES);
        return count -> {
            for (var tick = 0; tick < count / COROUTINES; tick++) {
                vm.advance(TICK_SECONDS);
            }
        };
    }

    /// Returns crossings of the host boundary with `i64` values in a VM of its own: each call calls `cross` through
    /// a typed entry point, raises `hit` through a typed raiser, writes and reads the host variable `selected` with
    /// `setLong` and `getLong`, and runs a snippet whose result is a `long`.
    private static IntConsumer i64Boundary() {
        var vm = Engine.builder()
                .declareClass(Ledger.class)
                .defineFunction(
                        "ecs.mix", LongBinaryOperator.class, (first, second) -> (first ^ second) & 0xF_FFFF_FFFFL)
                .declareHostArray("handles", ScriptType.I64)
                .declareEvent("hit", ScriptType.I64)
                .build()
                .newVm(_ -> {});
        vm.hostArray("handles").bind(1, new long[1]);
        var selected = vm.defineVariable("selected", ScriptType.I64, 0L);
        vm.load(Source.of("boundary.script", I64_MODULE));
        var cross = vm.function("boundary", "cross", LongUnaryOperator.class);
        var hit = vm.event("hit", LongConsumer.class);
        var snippet = vm.snippet("selected * 2i64", LongSupplier.class);
        return count -> repeat(count, call -> {
            results += cross.applyAsLong(call);
            hit.accept(call);
            selected.setLong(call);
            results += selected.getLong() + snippet.getAsLong();
        });
    }

    /// Returns calls of [#WATCHED_MODULE]'s `touch` in a VM of its own of an engine that `builder` builds: a metered
    /// or a timed one, whose meter or clock each call from the host starts and stops.
    private static IntConsumer touchCalls(Engine.Builder builder) {
        var vm = builder.build().newVm(_ -> {});
        vm.load(Source.of("touched.script", WATCHED_MODULE));
        var touch = vm.function("touched", "touch", IntUnaryOperator.class);
        return count -> repeat(count, call -> results += touch.applyAsInt(call));
    }

    /// Returns raises from the host, in a VM of its own, of the event `placed`, whose parameter is a struct that
    /// crosses as the record [ProbeSpot]: a record the host built once, which two handlers read.
    private static IntConsumer recordEvents() {
        var vm = Engine.builder()
                .declareStruct(ProbeSpot.class)
                .declareEvent("placed", ScriptType.of(ProbeSpot.class))
                .build()
                .newVm(_ -> {});
        vm.load(Source.of("placing.script", """
                var sum = 0.0;
                on placed(spot) { sum += spot.x; }
                on placed(spot) { sum -= spot.y; }
                export fn weigh(spot: ProbeSpot) -> f32 { return spot.x * 2.0 + spot.y + sum; }
                """));
        var placed = vm.event("placed", Placed.class);
        var weigh = vm.function("placing", "weigh", Weigh.class);
        var spot = new ProbeSpot(1, 2);
        return count -> repeat(count, _ -> {
            placed.placed(spot);
            results += weigh.weigh(spot);
        });
    }

    /// Returns reads and writes from the host, in a VM of its own, of host variables of type `i32` and `f32`
    /// through their typed accessors, and calls of a function that reads and writes them.
    private static IntConsumer hostVariables() {
        var vm = Engine.builder().build().newVm(_ -> {});
        var level = vm.defineVariable("level", ScriptType.I32, 0);
        var speed = vm.defineVariable("speed", ScriptType.F32, 0.0f);
        vm.load(Source.of("variables.script", """
                export fn bump(n: i32) -> i32 {
                    level += n % 3;
                    speed *= 0.5;
                    return level + i32(speed);
                }
                """));
        var bump = vm.function("variables", "bump", IntUnaryOperator.class);
        return count -> repeat(count, call -> {
            level.setInt(call);
            speed.setFloat(level.getInt());
            results += bump.applyAsInt(call) + speed.getFloat();
        });
    }

    /// Returns calls of `touch` in a VM of its own whose variable `variable` is watched and never changes: each
    /// call is an outermost host operation, which compares the watched value with its capture (milestone 9 design
    /// 3.3).
    private static IntConsumer watchedCalls(String variable) {
        var vm = Engine.builder().build().newVm(_ -> {});
        vm.load(Source.of("watched.script", WATCHED_MODULE));
        vm.watch("watched", variable, () -> {
            throw new IllegalStateException(variable + " changed");
        });
        var touch = vm.function("watched", "touch", IntUnaryOperator.class);
        return count -> repeat(count, call -> results += touch.applyAsInt(call));
    }

    /// Returns the fewest bytes the current thread allocates in [#RUNS] runs of [#MEASURED_CALLS] calls of
    /// `workload`, after [#WARM_UP_CALLS] calls.
    private static long measure(IntConsumer workload) {
        var allocated = allocatedBytesCounter();
        var thread = Thread.currentThread().threadId();
        workload.accept(WARM_UP_CALLS);
        var fewest = Long.MAX_VALUE;
        for (var run = 0; run < RUNS; run++) {
            var before = allocated.applyAsLong(thread);
            workload.accept(MEASURED_CALLS);
            fewest = Math.min(fewest, allocated.applyAsLong(thread) - before);
        }
        return fewest;
    }

    /// Calls `call` with each number from 0 to `count`, excluded.
    private static void repeat(int count, IntConsumer call) {
        for (var index = 0; index < count; index++) {
            call.accept(index);
        }
    }

    /// Makes `count` function values of the layout of the lambda `store` stores, an `i32` and a counted list
    /// captured, each kept until the next: what each of its calls must allocate, and no more (design 2.2).
    private static void newValuesInJava(int count) {
        var slot = FunctionSlot.unlinked(
                FunctionIdentity.function("probe", "kept"),
                new CaptureLayout(List.of("n"), List.of(), List.of("weights"), 0));
        for (var index = 0; index < count; index++) {
            keptValue = slot.newValue();
        }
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

    /// The host interface of `texts`, which takes a string.
    public interface Texts {
        int texts(int n, String given);
    }

    /// The host interface of `pick`, which returns a string.
    public interface Pick {
        String pick(int n);
    }

    /// The host interface of `weigh`, which takes a struct as its record.
    public interface Weigh {
        float weigh(ProbeSpot spot);
    }

    /// The host interface of the event `placed`.
    public interface Placed {
        void placed(ProbeSpot spot);
    }

    /// The declared class of the `i64` boundary workload: methods returning `long`, `int` and `float`, and a `long`
    /// field.
    public static final class Ledger {

        /// A balance, which scripts read and assign.
        @ScriptField
        public long balance;

        /// Creates a ledger with a balance of 0.
        public Ledger() {}

        /// Returns `handle` plus one.
        ///
        /// @param handle a handle
        /// @return the next handle
        public static long next(long handle) {
            return handle + 1;
        }

        /// Returns a count.
        ///
        /// @return 3
        public static int count() {
            return 3;
        }

        /// Returns `factor` times the balance's low bits.
        ///
        /// @param factor a factor
        /// @return the scaled value
        public float scale(float factor) {
            return factor * (balance & 0xFF);
        }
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
