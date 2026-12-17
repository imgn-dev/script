package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.internal.runtime.VmInvariants;
import java.io.DataInput;
import java.io.DataOutput;
import java.lang.invoke.MethodHandles;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.EnumSource;

/// Design 16.1: a VM saved, restored into a new VM with the same modules, checked (`VmInvariants`, a second save
/// equal to the first) and continued next to the original, which must print, return and save the same.
@ParameterizedClass
@EnumSource(Metering.class)
class SaveRoundTripTest {

    private final Metering metering;
    private final Engine engine;

    SaveRoundTripTest(Metering metering) {
        this.metering = metering;
        engine = builder().build();
    }

    private Engine.Builder builder() {
        return metering.builder()
                .declareStruct(SaveFixtures.Marker.class)
                .declareStruct(SaveFixtures.Stats.class)
                .declareClass(SaveFixtures.Direction.class)
                .declareClass(SaveFixtures.Item.class)
                .declareClass(SaveFixtures.Monster.class)
                .declareClass(SaveFixtures.Base.class)
                .declareClass(SaveFixtures.Leaf.class)
                .declareCodec("item", SaveFixtures.Item.class, new SaveFixtures.ItemCodec())
                .declareCodec("base", SaveFixtures.Base.class, new BaseCodec())
                .declareEvent("b", ScriptType.I32)
                .declareEvent("a")
                .defineFunction("weird", SaveFixtures.FloatSource.class, () -> Float.intBitsToFloat(0xFFC00123))
                .defineFunction("item", SaveFixtures.ItemSource.class, SaveFixtures.Item::new)
                .defineFunction("monster", SaveFixtures.MonsterSource.class, SaveFixtures.Monster::new)
                .defineFunction("leaf", MethodHandles.constant(SaveFixtures.Leaf.class, new SaveFixtures.Leaf()))
                .defineFunction("unpaired", SaveFixtures.TextSource.class, () -> "\uD800x");
    }

    @Test
    void scalarsAndStringsInEveryHolder() {
        var trip = RoundTrip.of(engine, """
                m: struct Pair { n: i32, s: string? }
                enum Slot { Empty, Held(i32, f32), Named { label: string, flag: bool } }
                var ints = [0, -1, i32.min, i32.max];
                var flags = [true, false];
                var floats = [0.0, -0.0, 1.0 / 0.0, -1.0 / 0.0, 1.4e-45, f32.nan, weird()];
                var texts = ["", "ascii", "caf\\u{e9}", "\\u{1F600} beyond", unpaired(), "ascii"];
                var nothing: string? = null;
                var pairs = [Pair { n: i32.min, s: "x" }, Pair { n: 1, s: null }];
                var slots = [Slot.Empty, Slot.Held(-1, -0.0), Slot.Named { label: unpaired(), flag: true }];
                var keyed = [i32.max: "max", -1: "minus", 0: ""];
                var byText = ["caf\\u{e9}": 1.4e-45, "": -0.0];
                var array = Array.filled(3, -1);
                fn capture(n: i32, f: f32, s: string, b: bool) -> fn() -> string {
                    return fn() => "${n} ${f} ${s} ${b}";
                }
                var captured = capture(i32.min, -0.0, "\\u{1F600}", true);
                export fn show() -> string {
                    return "${ints} ${flags} ${floats} ${texts} ${nothing == null}"
                        + " ${keyed} ${byText} ${array} ${captured()}";
                }
                export fn step() { ints.add(ints.length); texts.add("t"); keyed[ints.length] = "k"; }
                """);
        trip.saveAndRestore().callBoth("m", "show").callBoth("m", "step").callBoth("m", "show");
    }

    /// Coroutines of every wait, their frames holding values of every kind, round-trip into a VM that saves the
    /// same bytes twice and goes on tick for tick as the original (milestone 10 design 6).
    @Test
    void coroutinesOfEveryWait() {
        var trip = RoundTrip.of(engine, """
                m: struct Pair { n: i32, s: string }
                var log: List<string> = [];
                var handles: List<Coroutine> = [];
                coroutine fn child(n: i32) -> Pair {
                    wait next;
                    return Pair { n: n, s: "child" };
                }
                coroutine fn owner(texts: List<string>) {
                    let p = wait child(texts.length);
                    log.add("${p.n} ${p.s} ${texts}");
                }
                coroutine fn timer(seconds: f32, keys: Map<string, i32>) {
                    wait seconds;
                    log.add("timer ${keys}");
                }
                coroutine fn watcher(c: Coroutine) {
                    wait c;
                    log.add("watched ${c.done}");
                }
                coroutine fn walker() {
                    for name in ["a", "b", "c"] {
                        wait next;
                        log.add(name);
                    }
                }
                export fn begin() {
                    start owner(["x", "y"]);
                    let t = start timer(0.05, ["k": 1]);
                    handles.add(t);
                    start watcher(t);
                    start walker();
                }
                export fn show() -> string {
                    return "${log}";
                }
                """);
        trip.original().call("m", "begin");
        trip.saveAndRestore()
                .advanceBoth(1f / 60)
                .callBoth("m", "show")
                .saveAndRestore()
                .advanceBoth(1f / 60)
                .advanceBoth(1f / 60)
                .advanceBoth(1f / 60)
                .callBoth("m", "show");
        assertThat(String.valueOf(trip.restored().call("m", "show")))
                .contains("2 child", "\"c\"", "timer", "watched true");
    }

    @Test
    void javaValues() {
        var trip = RoundTrip.of(
                engine,
                vm -> vm.defineVariable("hero", ScriptType.of(SaveFixtures.Item.class), new SaveFixtures.Item(3)),
                """
                m: var held = item(1);
                var same = held;
                var equal = item(1);
                var items = [held, item(2), equal, held];
                var base: Base = leaf();
                var direction = Direction.SOUTH;
                var directions = [Direction.NORTH, Direction.SOUTH];
                var missing: Item? = null;
                var noCodec: Monster? = null;
                export fn show() -> string {
                    return "${held.id()} ${same.id()} ${equal.id()} ${items.length}"
                        + " ${direction == Direction.SOUTH} ${directions[0] == Direction.NORTH} ${missing == null}";
                }
                export fn identity() -> bool { return same == held && equal != held && items[3] == held; }
                export fn heroId() -> i32 { return hero.id(); }
                """);
        trip.saveAndRestore().callBoth("m", "show").callBoth("m", "identity").callBoth("m", "heroId");
        assertThat(trip.restored().call("m", "identity")).isEqualTo(true);
    }

    @Test
    void structsAndSumTypes() {
        var trip = RoundTrip.of(
                engine,
                vm -> vm.defineVariable(
                        "stats", ScriptType.of(SaveFixtures.Stats.class), new SaveFixtures.Stats(3, -0.0f)),
                """
                m: struct Inner { v: vec3, q: quat }
                struct Outer { inner: Inner, marker: Marker, stats: Stats, tag: Option<i32> }
                enum Tree { Leaf(i32), Node { left: Option<i32>, right: Result<i32, string> } }
                enum E0 { A, B }
                var outer = Outer {
                    inner: Inner { v: vec3(1.0, -0.0, 3.0), q: quat(0.0, 0.0, 0.6, 0.8) },
                    marker: Marker {},
                    stats: Stats { hp: 7, speed: 1.5 },
                    tag: Some(i32.min),
                };
                var trees = [
                    Tree.Leaf(1),
                    Tree.Node { left: None, right: Err("no") },
                    Tree.Node { left: Some(2), right: Ok(3) },
                ];
                var nested: Option<Option<Result<Option<i32>, string>>> = Some(Some(Ok(None)));
                var unit = E0.B;
                var markers = [Marker {}, Marker {}];
                var v2 = vec2(3.0, 4.0);
                var v4 = vec4(1.0, 2.0, 3.0, 4.0);
                export fn show() -> string {
                    return "${outer.inner.v} ${outer.inner.q} ${outer.stats.hp} ${trees.length}"
                        + " ${markers.length} ${v2} ${v4}";
                }
                export fn bump() { stats = Stats { hp: stats.hp + 1, speed: stats.speed }; }
                export fn hp() -> i32 { return stats.hp; }
                """);
        trip.saveAndRestore().callBoth("m", "show").callBoth("m", "bump").callBoth("m", "hp");
    }

    /// The saved writable host variables of script-value types take their saved values, a struct one included;
    /// the host binds the others.
    @Test
    void hostVariablesTakeTheirSavedValues() {
        var trip = RoundTrip.of(
                engine,
                vm -> {
                    vm.defineVariable("gold", ScriptType.I32, 1);
                    vm.defineVariable("player.name", ScriptType.STRING, "host");
                    vm.defineVariable("stats", ScriptType.of(SaveFixtures.Stats.class), new SaveFixtures.Stats(1, 1f));
                    vm.defineReadOnlyVariable("level", ScriptType.I32, 3);
                },
                """
                m: export fn change() { gold = 7; player.name = "script"; stats = Stats { hp: 9, speed: -0.0 }; }
                export fn show() -> string { return "${gold} ${player.name} ${stats.hp} ${stats.speed} ${level}"; }
                """);
        trip.original().call("m", "change");
        trip.saveAndRestore().callBoth("m", "show");
        assertThat(trip.restored().call("m", "show")).isEqualTo("7 script 9 -0.0 3");
        assertThat(trip.restored().variable("stats").get()).isEqualTo(new SaveFixtures.Stats(9, -0.0f));
    }

    /// B1: 31 nested two-variant enums.
    @Test
    void thirtyOneNestedSumTypes() {
        var text = new StringBuilder("m: enum N0 { A, B }\n");
        for (var level = 1; level <= 30; level++) {
            text.append("enum N")
                    .append(level)
                    .append(" { A, B(N")
                    .append(level - 1)
                    .append(") }\n");
        }
        var value = new StringBuilder("N0.B");
        for (var level = 1; level <= 30; level++) {
            value.insert(0, "N" + level + ".B(").append(")");
        }
        text.append("var deep = ").append(value).append(";\nexport fn reset() { deep = N30.A; }\n");
        RoundTrip.of(engine, text.toString()).saveAndRestore().callBoth("m", "reset");
    }

    @Test
    void collections() {
        var trip = RoundTrip.of(engine, """
                k: export var none: List<i32> = [];
                export var stock: Map<string, i32> = [:];
                export fn fill() {
                    stock["q"] = 9;
                    stock["x"] = 1;
                    stock.remove("q");
                    stock["q"] = 2;
                }
                export fn grow() { none.add(2); }
                """, """
                m: import k;
                var none: List<i32> = [];
                var mortal: List<i32> = [];
                var shared = [1, 2];
                var holders = [shared, shared];
                struct Nest { inner: List<Nest> }
                var x: List<Nest> = [];
                var points: List<vec2> = [vec2(1.0, 2.0)];
                var byStruct = [vec2(1.0, 2.0): "one"];
                export fn fill() {
                    mortal = [];
                    mortal.add(1);
                    mortal.removeAt(0);
                    for i in 0..40 { x = [Nest { inner: x }, Nest { inner: x }]; }
                    k.fill();
                }
                export fn show() -> string {
                    return "${none} ${k.none} ${mortal} ${holders} ${k.stock} ${points} ${byStruct} ${x.length}";
                }
                export fn grow() { none.add(1); k.grow(); shared.add(3); mortal.add(4); }
                """);
        trip.original().call("m", "fill");
        trip.saveAndRestore().callBoth("m", "show").callBoth("m", "grow").callBoth("m", "show");
    }

    @Test
    void functionValues() {
        var trip = RoundTrip.of(engine, """
                m: struct Money {
                    cents: i32
                    fn doubled(self) -> Money { return Money { cents: self.cents * 2 }; }
                    operator +(self, other: Money) -> Money { return Money { cents: self.cents + other.cents }; }
                }
                fn triple(n: i32) -> i32 { return n * 3; }
                fn adder(k: i32) -> fn(i32) -> i32 { return fn(x: i32) => x + k; }
                var named: fn(i32) -> i32 = triple;
                var free: fn(i32) -> i32 = fn(x: i32) => x - 1;
                var mortal = adder(10);
                var both = [mortal, mortal, named];
                var method: fn(Money) -> Money = fn(m: Money) => m.doubled();
                var plus: fn(Money, Money) -> Money = fn(a: Money, b: Money) => a + b;
                export fn show() -> string {
                    let money = method(Money { cents: 2 }).cents + plus(Money { cents: 1 }, Money { cents: 2 }).cents;
                    return "${named(2)} ${free(2)} ${mortal(2)} ${both[1](1)} ${money}";
                }
                export fn swap() { mortal = adder(20); both.add(mortal); }
                """);
        trip.saveAndRestore().callBoth("m", "show").callBoth("m", "swap").callBoth("m", "show");
    }

    /// A value taken through the global path a module publishes binds to the VM's value of the path.
    @Test
    void valuesOfGlobalPaths() {
        var trip = RoundTrip.of(engine, """
                p: export global fn bonus(n: i32) -> i32 { return n + 100; }
                """, """
                q: import p;
                var published: fn(i32) -> i32 = bonus;
                var both = [published, published];
                export fn show() -> string { return "${published(1)} ${both[1](3)}"; }
                """);
        trip.saveAndRestore().callBoth("q", "show");
        assertThat(trip.restored().call("q", "show")).isEqualTo("101 103");
        // The value of a path no restoring unit mentions any more is linked by the restore.
        var vm = engine.newVm(_ -> {});
        vm.restore(
                SavedVm.parse(trip.bytes()),
                engine.compileAll(
                        List.of(
                                Source.of("p.script", "export global fn bonus(n: i32) -> i32 { return n + 100; }"),
                                Source.of("q.script", """
                                        var published: fn(i32) -> i32 = fn(x: i32) => x;
                                        var both: List<fn(i32) -> i32> = [];
                                        export fn show() -> string { return "${published(1)} ${both[1](3)}"; }
                                        """)),
                        vm.definitions()));
        VmInvariants.check(vm);
        assertThat(vm.call("q", "show")).isEqualTo("101 103");
    }

    @Test
    void anUnavailableValueOfAFailedInstallation() {
        var trip = RoundTrip.of(engine, """
                k: fn none() -> i32 { return 0; }
                export var kept: fn() -> i32 = none;
                export var lambdas: List<fn() -> i32> = [];
                export fn keep(f: fn() -> i32) { kept = f; }
                export fn add(f: fn() -> i32) { lambdas.add(f); }
                export fn count() -> i32 { return lambdas.length; }
                export fn callKept() -> i32 { return kept(); }
                export fn callLambda() -> i32 { return lambdas[0](); }
                """);
        try {
            trip.original().load(Source.of("f.script", """
                    import k;
                    fn seven() -> i32 { return 7; }
                    fn make(n: i32) -> fn() -> i32 { return fn() => n; }
                    k.keep(seven);
                    k.add(make(4));
                    let broken = 1 / 0;
                    """));
        } catch (ScriptTrap expected) {
            // The failed installation leaves unavailable values behind (B5).
        }
        trip.saveAndRestore().callBoth("k", "count");
        for (var function : List.of("callKept", "callLambda")) {
            var messages = new ArrayList<String>();
            for (var vm : List.of(trip.original(), trip.restored())) {
                assertThatThrownBy(() -> vm.call("k", function))
                        .isInstanceOfSatisfying(ScriptTrap.class, trap -> messages.add(trap.getMessage()));
            }
            assertThat(messages.get(1)).isEqualTo(messages.get(0)).contains("unavailable");
        }
        trip.assertSameState();
    }

    @Test
    void unavailableValuesOfTwoFailedInstallationsOfOneModule() {
        var trip = RoundTrip.of(engine, """
                k: fn none() -> i32 { return 0; }
                export var kept: fn() -> i32 = none;
                export var later: fn() -> bool = fn() => false;
                export fn keep(f: fn() -> i32) { kept = f; }
                export fn keepLater(f: fn() -> bool) { later = f; }
                export fn callKept() -> i32 { return kept(); }
                export fn callLater() -> bool { return later(); }
                """);
        var failures = List.of("""
                import k;
                fn seven() -> i32 { return 7; }
                k.keep(seven);
                let broken = 1 / 0;
                """, """
                import k;
                fn seven() -> bool { return true; }
                k.keepLater(seven);
                let broken = 1 / 0;
                """);
        for (var failure : failures) {
            assertThatThrownBy(() -> trip.original().load(Source.of("f.script", failure)))
                    .isInstanceOf(ScriptTrap.class);
        }
        trip.saveAndRestore();
        for (var function : List.of("callKept", "callLater")) {
            for (var vm : List.of(trip.original(), trip.restored())) {
                assertThatThrownBy(() -> vm.call("k", function))
                        .isInstanceOfSatisfying(
                                ScriptTrap.class,
                                trap -> assertThat(trap.getMessage()).contains("unavailable"));
            }
        }
        trip.assertSameState();
    }

    @Test
    void subscriptions() {
        var trip = RoundTrip.of(engine, """
                p: var log = 0;
                on b(n: i32) { print("p declared ${n}"); }
                var first = events.b.subscribe(fn(n: i32) => print("p first ${n}"));
                """, """
                q: var cancelled = events.a.subscribe(fn() => print("never"));
                var again = cancelled;
                var second = events.b.subscribe(fn(n: i32) => print("q second ${n}"));
                var watcher = events.a.subscribe(fn() => second.cancel());
                on a() { print("q declared"); }
                export fn init() { cancelled.cancel(); }
                export fn stop() { second.cancel(); events.b.subscribe(fn(n: i32) => print("q third ${n}")); }
                """);
        trip.original().call("q", "init");
        trip.saveAndRestore()
                .raiseBoth("b", 1)
                .raiseBoth("a")
                .callBoth("q", "stop")
                .raiseBoth("b", 2)
                .raiseBoth("a");
    }

    /// A cancelled subscription is read without a handler: the values after it keep their holders.
    @Test
    void aCancelledSubscriptionBeforeOtherValues() {
        var trip = RoundTrip.of(engine, """
                p: var log = 7;
                var first = events.b.subscribe(fn(n: i32) => print("p first ${n}"));
                var after = [log];
                export fn init() { first.cancel(); }
                export fn show() -> string { return "${log} ${after}"; }
                """);
        trip.original().call("p", "init");
        trip.saveAndRestore().callBoth("p", "show").raiseBoth("b", 1);
    }

    @Test
    void theGeneratorContinues() {
        var trip = RoundTrip.of(engine, """
                m: export fn draws(count: i32) -> string {
                    var text = "";
                    for i in 0..count { text = text + "${random.range(0, 1000000)},"; }
                    return text;
                }
                """);
        trip.original().call("m", "draws", 17);
        trip.saveAndRestore().callBoth("m", "draws", 1000);
    }

    /// A holder's type is the same type in the same code even where it names a struct, a sum type or a Java class
    /// that no saved value selects, such as the payload of a `None` or of an `Ok` holder's error.
    @Test
    void typesNoSavedValueSelects() {
        var trip = RoundTrip.of(engine, """
                m: struct Point { x: i32 }
                enum Shape { Dot, Box(i32) }
                var point: Option<Point> = None;
                var shape: Option<Shape> = None;
                var found: Result<i32, Monster> = Ok(1);
                var both: Result<Option<Point>, Shape> = Ok(None);
                export fn show() -> string {
                    point = Some(Point { x: 2 });
                    return "${point == Some(Point { x: 2 })} ${shape == None} ${found == Ok(1)} ${both == Ok(None)}";
                }
                """);
        trip.saveAndRestore().callBoth("m", "show");
    }

    /// `toList` and `toArray` share their receiver's storage, which a list and an array can then both hold.
    @Test
    void storageHeldAsListAndArray() {
        var trip = RoundTrip.of(engine, """
                m: var items = [1, 2, 3];
                let frozen = items.toArray();
                var back = frozen.toList();
                export fn show() -> string {
                    items.add(4);
                    back[0] = 9;
                    return "${items.length} ${frozen[0]} ${frozen.length} ${back[0]}";
                }
                """);
        trip.saveAndRestore().callBoth("m", "show").callBoth("m", "show");
    }

    /// The unit value `()` is the payload of `Option<()>` and `Result<(), E>` in every holder.
    @Test
    void unitPayloads() {
        var trip = RoundTrip.of(engine, """
                m: var flag: Option<()> = Some();
                var done: Result<(), string> = Ok();
                var flags: List<Option<()>> = [Some(), None, Some()];
                var results: Map<i32, Result<(), i32>> = [1: Ok(), 2: Err(3)];
                var deep: Option<Result<(), Option<string>>> = Some(Err(None));
                export fn show() -> string {
                    flags.add(None);
                    return "${flag == Some()} ${done == Ok()} ${flags.length} ${results[2] == Err(3)} "
                            + "${deep == Some(Err(None))}";
                }
                """);
        trip.saveAndRestore().callBoth("m", "show").callBoth("m", "show");
    }

    @Test
    void hostArraysOptedInAndNot() {
        var engine = metering.builder()
                .declareHostArray("speeds", ScriptType.F32)
                .saveHostArray("speeds")
                .declareHostArray("counts", ScriptType.I32)
                .build();
        var speeds = new float[] {Float.NaN, 1.5f, 9f};
        var trip = RoundTrip.of(
                engine,
                vm -> {
                    vm.hostArray("speeds").bind(2, speeds.clone());
                    vm.hostArray("counts").bind(1, new int[] {5, 6});
                },
                """
                m: export fn show() -> string { return "${speeds.length} ${speeds[1]} ${counts.length} ${counts[0]}"; }
                export fn change() { speeds[1] = 2.5; counts[0] = 9; }
                """);
        trip.original().call("m", "change");
        trip.original().hostArray("speeds").setLength(3);
        trip.saveAndRestore();
        assertThat(trip.restored().call("m", "show")).isEqualTo("3 2.5 1 5");
    }

    /// The codec of [SaveFixtures.Base] and its subclasses: one leaf.
    private static final class BaseCodec implements ValueCodec<SaveFixtures.Base> {

        @Override
        public void write(SaveFixtures.Base value, DataOutput output) {}

        @Override
        public SaveFixtures.Base read(DataInput input) {
            return new SaveFixtures.Leaf();
        }
    }
}
