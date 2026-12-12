package be.imgn.script.internal.save;

import be.imgn.script.Engine;
import be.imgn.script.SaveFixtures;
import be.imgn.script.ScriptType;
import java.util.List;

/// The well-formed saves the truncation, mutation and fuzzing tests start from (milestone 7 design 16.5): small
/// (at most 2 KB each, so that every offset can be tried) and together covering every section, every type kind,
/// every object kind and every leaf encoding the writer produces.
final class SaveSeeds {

    /// The largest seed, in bytes.
    static final int MAXIMUM_SIZE = 2 * 1024;

    private static final List<byte[]> SEEDS =
            List.of(empty(), filled(), sums(), keys(), sharing(), handlers(), host(), javaValues());

    private SaveSeeds() {}

    /// Returns the seeds; the caller must not change their bytes.
    static List<byte[]> all() {
        return SEEDS;
    }

    private static byte[] empty() {
        return Engine.builder().build().newVm(_ -> {}).save();
    }

    /// Lists of structs with strings and Java values, a map with holes, a capturing lambda and a subscription.
    private static byte[] filled() {
        return SaveDeterminismTest.filled(true).save();
    }

    /// Nested sum types, `Option`, `Result` and a fieldless variant.
    private static byte[] sums() {
        return SaveDeterminismTest.vmOf("""
                enum Shape { Dot, Circle(f32), Box { w: f32, h: f32 } }
                var shapes = [Shape.Dot, Shape.Circle(2.0), Shape.Box { w: 1.0, h: 2.0 }, Shape.Circle(3.0)];
                var some: Option<i32> = Some(3);
                var none: Option<string> = None;
                var failed: Result<i32, string> = Err("bad");
                var options = [Some(Shape.Dot), None, Some(Shape.Circle(1.0))];
                """ + SaveDeterminismTest.nestedSums(2)).save();
    }

    /// Maps keyed by every key type.
    private static byte[] keys() {
        return SaveDeterminismTest.vmOf("""
                enum Key { A, B(i32), C { s: string?, f: f32 } }
                struct Pair { a: i32, b: Option<bool> }
                var byEnum = [Key.A: 1, Key.B(2): 2, Key.C { s: null, f: 0.0 }: 4, Key.C { s: "x", f: -0.0 }: 5];
                var byPair = [Pair { a: 1, b: None }: "a", Pair { a: 1, b: Some(true) }: "b"];
                var byText: Map<string?, i32> = [null: 0, "": 1, "a": 2];
                var byFloat = [0.0: 1, -0.0: 2, 0.0 / 0.0: 3];
                var byBool = [true: [1], false: [2, 3]];
                """).save();
    }

    /// Lists shared and nested, an empty list, arrays, strings in UTF-16 and a list of nullable strings.
    private static byte[] sharing() {
        return SaveDeterminismTest.vmOf("""
                var inner = [1, 2];
                var outer = [inner, inner, [], [3]];
                var deeper = [outer, outer];
                var texts: List<string?> = ["", "ascii", "caf\\u{e9}", "\\u{65e5}\\u{672c}", null, "ascii"];
                var flags = [true, false, true];
                var floats = [0.0, -0.0, 1.0 / 0.0, 0.0 / 0.0];
                var vectors = [vec3(1.0, 2.0, 3.0)];
                """).save();
    }

    /// Named, global and capturing functions, handlers, an active and a cancelled subscription.
    private static byte[] handlers() {
        var vm = SaveDeterminismTest.vmOf("""
                fn double(x: i32) -> i32 { return x * 2; }
                var named: fn(i32) -> i32 = double;
                var lambda = fn(x: i32) => x + 1;
                fn capture(n: i32, seen: List<i32>) -> fn() -> i32 { return fn() => n + seen.length; }
                var captured = capture(3, [1]);
                var handle = events.a.subscribe(fn() => print("a"));
                var other = events.b.subscribe(fn(x: i32) => print("${x}"));
                fn hold(h: Subscription) -> fn() { return fn() => h.cancel(); }
                var holder = events.a.subscribe(hold(handle));
                export fn stop() { other.cancel(); }
                """);
        vm.call("m", "stop");
        return vm.save();
    }

    /// Host variables, saved and not, and a saved host array.
    private static byte[] host() {
        var vm = Engine.builder()
                .declareClass(SaveFixtures.Item.class)
                .declareHostArray("speeds", ScriptType.F32)
                .saveHostArray("speeds")
                .build()
                .newVm(_ -> {});
        vm.hostArray("speeds").bind(2, new float[] {Float.NaN, 1.5f, 9f});
        vm.defineVariable("player.gold", ScriptType.I32, 12);
        vm.defineVariable("player.name", ScriptType.STRING, "Aria");
        vm.defineVariable("hero", ScriptType.of(SaveFixtures.Item.class), new SaveFixtures.Item(3));
        return vm.save();
    }

    /// Codec values shared and nullable, and enum constants.
    private static byte[] javaValues() {
        return SaveDeterminismTest.vmOf("""
                var held = item(1);
                var same = held;
                var equal = item(1);
                var items = [held, item(2), equal];
                var direction = Direction.NORTH;
                var directions = [Direction.NORTH, Direction.SOUTH];
                var missing: Item? = null;
                """).save();
    }
}
