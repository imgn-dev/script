package be.imgn.script.internal.save;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Engine;
import be.imgn.script.SaveFixtures;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.Vm;
import be.imgn.script.internal.runtime.VmInvariants;
import java.util.ArrayList;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/// The same VM state always saves to the same bytes (milestone 7 design 12, D1): whatever the order in which
/// objects, strings and Java objects were created, whatever their identity hashes, and however a map's entries
/// were removed and inserted again. Sharing is saved once, and nested sum types cost the bytes of their values.
class SaveDeterminismTest {

    static final String STATE = """
            struct Hit { damage: i32, label: string?, target: Item? }
            enum Weapon { Sword { reach: f32 }, Bow(i32), Fists }
            var a: List<i32> = [];
            var b: List<i32> = [];
            var both: List<List<i32>> = [];
            var stock: Map<string, i32> = [:];
            var items: List<Item> = [];
            var words: List<string> = [];
            var hits: List<Hit> = [];
            var weapons = [Weapon.Sword { reach: 1.5 }, Weapon.Fists, Weapon.Bow(3)];
            var directions = [Direction.SOUTH, Direction.NORTH, Direction.SOUTH];
            fn adder(k: i32, seen: List<i32>) -> fn(i32) -> i32 {
                return fn(x: i32) => x + k + seen.length;
            }
            var add = adder(2, [1]);
            var subscription = events.b.subscribe(fn(n) => print("b ${n}"));
            export fn fill(forward: bool) {
                let x = "a";
                let y = "c";
                if forward {
                    a = [1];
                    b = [2];
                    stock["x"] = 1;
                    stock["y"] = 2;
                    let first = item(1);
                    let second = item(2);
                    items = [first, second, first];
                    words = [x + "b", y + "d"];
                } else {
                    b = [2];
                    a = [1];
                    stock["q"] = 9;
                    stock["x"] = 1;
                    stock.remove("q");
                    stock["y"] = 2;
                    stock["z"] = 3;
                    stock.remove("z");
                    let second = item(2);
                    let first = item(1);
                    let cd = y + "d";
                    let ab = x + "b";
                    items = [first, second, first];
                    words = [ab, cd];
                }
                both = [a, b, a];
                hits = [
                    Hit { damage: 3, label: words[0], target: items[1] },
                    Hit { damage: 4, label: null, target: null },
                ];
                add = adder(5, both[1]);
                events.a.subscribe(fn() => print("a ${a.length}"));
            }
            """;

    /// Returns a new engine of the classes, codec, function and events the scripts of these tests use.
    static Engine engine() {
        return Engine.builder()
                .declareClass(SaveFixtures.Item.class)
                .declareClass(SaveFixtures.Direction.class)
                .declareCodec("item", SaveFixtures.Item.class, new SaveFixtures.ItemCodec())
                .defineFunction("item", SaveFixtures.ItemSource.class, SaveFixtures.Item::new)
                .declareEvent("b", ScriptType.I32)
                .declareEvent("a")
                .build();
    }

    static Vm vmOf(String script) {
        var vm = engine().newVm(_ -> {});
        vm.load(Source.of("m.script", script));
        return vm;
    }

    static Vm filled(boolean forward) {
        var vm = vmOf(STATE);
        vm.call("m", "fill", forward);
        return vm;
    }

    @Test
    void savingTwiceGivesTheSameBytes() {
        var vm = filled(true);

        var first = vm.save();
        var second = vm.save();

        assertThat(second).isEqualTo(first);
        VmInvariants.check(vm);
    }

    /// Two VMs of two engines built alike, running the same code, hold distinct Java objects with other identity
    /// hashes: their saves are the same.
    @Test
    void twoVmsBuiltByTheSameScriptGiveTheSameBytes() {
        assertThat(filled(true).save()).isEqualTo(filled(true).save());
        assertThat(filled(false).save()).isEqualTo(filled(false).save());
    }

    /// Storages, strings and Java objects created in another order, and a map whose removed keys leave holes,
    /// give the same bytes when the state is the same.
    @Test
    void theOrderOfCreationDoesNotMatter() {
        assertThat(filled(false).save()).isEqualTo(filled(true).save());
    }

    /// Every kind of value of design 16.1 the writer meets saves, and saves alike from two VMs.
    @Test
    void everyKindOfValueSavesAlikeFromTwoVms() {
        assertThat(everyKind().save()).isEqualTo(everyKind().save());
    }

    static Vm everyKind() {
        var vm = Engine.builder()
                .declareClass(SaveFixtures.Item.class)
                .declareClass(SaveFixtures.Direction.class)
                .declareStruct(SaveFixtures.Stats.class)
                .declareCodec("item", SaveFixtures.Item.class, new SaveFixtures.ItemCodec())
                .defineFunction("item", SaveFixtures.ItemSource.class, SaveFixtures.Item::new)
                .declareEvent("a")
                .build()
                .newVm(_ -> {});
        vm.defineVariable("stats", ScriptType.of(SaveFixtures.Stats.class), new SaveFixtures.Stats(3, 1.5f));
        vm.defineVariable("player.name", ScriptType.STRING, "Aria");
        vm.load(Source.of("first.script", """
                export global fn spawn(n: i32) -> i32 { return n; }
                var other = events.a.subscribe(fn() => print("first"));
                """));
        vm.load(Source.of("m.script", """
                struct Inner { v: vec3, q: quat, flag: bool }
                struct Outer { inner: Inner, name: string?, tags: List<string> }
                enum Shape { Dot, Circle(f32), Box { w: f32, h: f32 } }
                struct Money {
                    cents: i32
                    operator +(self, other: Money) -> Money {
                        return Money { cents: self.cents + other.cents };
                    }
                }
                var ints = [0, -1, -2147483648, 2147483647];
                var flags = [true, false];
                var floats = [0.0, -0.0, 1.0 / 0.0, -1.0 / 0.0, 0.0 / 0.0];
                var texts: List<string?> = ["", "ascii", "caf\\u{e9}", "\\u{65e5}\\u{672c}", null];
                var some: Option<i32> = Some(3);
                var none: Option<string> = None;
                var failed: Result<i32, string> = Err("bad");
                var succeeded: Result<i32, string> = Ok(1);
                var outer = Outer {
                    inner: Inner { v: vec3(1.0, 2.0, 3.0), q: quat(0.0, 0.0, 0.6, 0.8), flag: true },
                    name: null,
                    tags: [],
                };
                var shapes = [Shape.Dot, Shape.Circle(2.0), Shape.Box { w: 1.0, h: 2.0 }];
                var byShape = ["dot": Shape.Dot, "box": Shape.Box { w: 3.0, h: 4.0 }];
                var moneys = [Money { cents: 1 } + Money { cents: 2 }];
                var empty: List<i32> = [];
                fn double(x: i32) -> i32 { return x * 2; }
                var named: fn(i32) -> i32 = double;
                var lambda = fn(x: i32) => x + 1;
                fn capture(n: i32, seen: List<i32>) -> fn() -> i32 { return fn() => n + seen.length; }
                var captured = capture(3, ints);
                var published: fn(i32) -> i32 = spawn;
                var handle = events.a.subscribe(fn() => print("a"));
                fn hold(h: Subscription) -> fn() { return fn() => h.cancel(); }
                var holder = events.a.subscribe(hold(handle));
                var held = item(1);
                var same = held;
                var equal = item(1);
                var direction = Direction.NORTH;
                var missing: Item? = null;
                """));
        return vm;
    }

    /// Many Java objects, made in the reverse of the order the walk meets them, are numbered in walk order.
    @Test
    void javaObjectsAreNumberedInWalkOrder() {
        var count = 200;
        var script = """
                var items: List<Item> = [];
                var backwards: List<Item> = [];
                export fn fill(n: i32) {
                    var i = n - 1;
                    while i >= 0 {
                        backwards.add(item(i));
                        i -= 1;
                    }
                    var j = n - 1;
                    while j >= 0 {
                        items.add(backwards[j]);
                        j -= 1;
                    }
                }
                """;
        var vm = vmOf(script);
        vm.call("m", "fill", count);
        var other = vmOf(script);
        other.call("m", "fill", count);

        var save = vm.save();

        var expectedTable = IntStream.range(0, count)
                .mapToObj(id -> "00 00 04 00 00 %02x %02x".formatted(id >>> 8, id & 0xFF))
                .collect(Collectors.joining(" ", "c8 01 ", ""));
        assertThat(SaveFiles.sections(save).get(3)).isEqualTo(SaveFiles.normalised(expectedTable));
        assertThat(other.save()).isEqualTo(save);
    }

    /// Sharing costs nothing: a list holding the previous list twice, 40 times over, is 41 objects (design 4.5,
    /// M5 16), in a save of a few hundred bytes.
    @Test
    void nestedSharingSavesEachObjectOnce() {
        var vm = vmOf("""
                struct Node { kids: List<Node> }
                var x = [Node { kids: [] }];
                for i in 0..40 {
                    x = [Node { kids: x }, Node { kids: x }];
                }
                """);

        var save = vm.save();

        assertThat(objectCount(save)).isEqualTo(41);
        assertThat(save.length).isLessThan(1_000);
    }

    /// 31 nested two-variant enums, each variant holding the next, have 2^31 logical leaves; a list of them
    /// saves in work and size linear in its values, since only selected variants are entered (FMT5): a walk of
    /// every logical leaf would not end, and its meter stops it at the bound ([WorkMeter]). The timeout only
    /// guards against a hang.
    @Test
    @Timeout(60)
    void deeplyNestedSumTypesSaveInLinearWorkAndSize() {
        // Each value is 31 tags and an i32, whatever its variants.
        var perThousand = 1_000 * (31 + 4);
        var sizes = new ArrayList<Integer>();
        var works = new ArrayList<Long>();
        for (var count = 1_000; count <= 3_000; count += 1_000) {
            var vm = vmOf(nestedSums(count));
            var saved = WorkMeter.measure((long) perThousand * count / 1_000, vm::save);
            sizes.add(saved.result().length);
            works.add(saved.work());
        }

        assertThat(works.get(2) - works.get(1)).isEqualTo(works.get(1) - works.get(0));
        assertThat(sizes.get(1) - sizes.get(0)).isEqualTo(perThousand);
        assertThat(sizes.get(2) - sizes.get(1)).isEqualTo(perThousand);
    }

    static String nestedSums(int count) {
        var depth = 31;
        var script = new StringBuilder();
        script.append("enum E")
                .append(depth - 1)
                .append(" { A")
                .append(depth - 1)
                .append("(i32), B")
                .append(depth - 1)
                .append("(i32) }\n");
        for (var level = depth - 2; level >= 0; level--) {
            var next = "E" + (level + 1);
            script.append("enum E")
                    .append(level)
                    .append(" { A")
                    .append(level)
                    .append('(')
                    .append(next)
                    .append("), B")
                    .append(level)
                    .append('(')
                    .append(next)
                    .append(") }\n");
        }
        script.append("var values: List<E0> = [];\n")
                .append("for i in 0..")
                .append(count)
                .append(" {\n")
                .append("    if i % 2 == 0 {\n")
                .append("        values.add(")
                .append(nestedValue(depth, level -> true))
                .append(");\n")
                .append("    } else {\n")
                .append("        values.add(")
                .append(nestedValue(depth, level -> level % 3 == 0))
                .append(");\n")
                .append("    }\n")
                .append("}\n");
        return script.toString();
    }

    /// Returns the text of a value of `E0` whose variant at each level is `A` where `selectsA` holds, else `B`,
    /// with `i` innermost.
    private static String nestedValue(int depth, Predicate<Integer> selectsA) {
        var text = new StringBuilder();
        for (var level = 0; level < depth; level++) {
            text.append('E')
                    .append(level)
                    .append('.')
                    .append(selectsA.test(level) ? 'A' : 'B')
                    .append(level)
                    .append('(');
        }
        text.append('i');
        text.append(")".repeat(depth));
        return text.toString();
    }

    /// Returns the number of objects of `save`: the count that starts its `OBJECTS` section.
    private static int objectCount(byte[] save) {
        var bytes = SaveFiles.bytes(SaveFiles.sections(save).get(4));
        var count = 0;
        var shift = 0;
        for (var position = 0; ; position++) {
            var next = bytes[position] & 0xFF;
            count |= (next & 0x7F) << shift;
            if ((next & 0x80) == 0) {
                return count;
            }
            shift += 7;
        }
    }
}
