package be.imgn.script.internal.save;

import be.imgn.script.Engine;
import be.imgn.script.SaveFixtures;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.Vm;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

/// The well-formed saves the truncation, mutation and fuzzing tests start from (milestone 7 design 16.5): small
/// (at most 2 KB each, so that every offset can be tried) and together covering every section, every type kind,
/// every object kind and every leaf encoding the writer produces. Each seed keeps what made it, so that the
/// inputs that parse can be restored with the seed's own modules ([RestoreOracle]).
final class SaveSeeds {

    /// The largest seed, in bytes.
    static final int MAXIMUM_SIZE = 2 * 1024;

    private static final List<Seed> SEEDS =
            List.of(empty(), filled(), sums(), keys(), sharing(), handlers(), host(), javaValues(), coroutines());

    private static final List<byte[]> BYTES = bytesOf(SEEDS);

    private SaveSeeds() {}

    /// Returns the bytes of the seeds; the caller must not change them.
    static List<byte[]> all() {
        return BYTES;
    }

    /// Returns the seeds.
    static List<Seed> seeds() {
        return SEEDS;
    }

    private static List<byte[]> bytesOf(List<Seed> seeds) {
        var bytes = new ArrayList<byte[]>();
        seeds.forEach(seed -> bytes.add(seed.bytes()));
        return List.copyOf(bytes);
    }

    private static Seed empty() {
        return Seed.of(Engine.builder().build(), _ -> {}, null, _ -> {});
    }

    /// Lists of structs with strings and Java values, a map with holes, a capturing lambda and a subscription.
    private static Seed filled() {
        return Seed.of(
                SaveDeterminismTest.engine(), _ -> {}, SaveDeterminismTest.STATE, vm -> vm.call("m", "fill", true));
    }

    /// Nested sum types, `Option`, `Result` and a fieldless variant.
    private static Seed sums() {
        return script("""
                enum Shape { Dot, Circle(f32), Box { w: f32, h: f32 } }
                var shapes = [Shape.Dot, Shape.Circle(2.0), Shape.Box { w: 1.0, h: 2.0 }, Shape.Circle(3.0)];
                var some: Option<i32> = Some(3);
                var none: Option<string> = None;
                var failed: Result<i32, string> = Err("bad");
                var options = [Some(Shape.Dot), None, Some(Shape.Circle(1.0))];
                """ + SaveDeterminismTest.nestedSums(2), _ -> {});
    }

    /// Maps keyed by every key type.
    private static Seed keys() {
        return script("""
                enum Key { A, B(i32), C { s: string?, f: f32 } }
                struct Pair { a: i32, b: Option<bool> }
                var byEnum = [Key.A: 1, Key.B(2): 2, Key.C { s: null, f: 0.0 }: 4, Key.C { s: "x", f: -0.0 }: 5];
                var byPair = [Pair { a: 1, b: None }: "a", Pair { a: 1, b: Some(true) }: "b"];
                var byText: Map<string?, i32> = [null: 0, "": 1, "a": 2];
                var byFloat = [0.0: 1, -0.0: 2, 0.0 / 0.0: 3];
                var byBool = [true: [1], false: [2, 3]];
                """, _ -> {});
    }

    /// Lists shared and nested, an empty list, arrays, strings in UTF-16 and a list of nullable strings.
    private static Seed sharing() {
        return script("""
                var inner = [1, 2];
                var outer = [inner, inner, [], [3]];
                var deeper = [outer, outer];
                var texts: List<string?> = ["", "ascii", "caf\\u{e9}", "\\u{65e5}\\u{672c}", null, "ascii"];
                var flags = [true, false, true];
                var floats = [0.0, -0.0, 1.0 / 0.0, 0.0 / 0.0];
                var vectors = [vec3(1.0, 2.0, 3.0)];
                """, _ -> {});
    }

    /// Named, global and capturing functions, handlers, an active and a cancelled subscription.
    private static Seed handlers() {
        return script("""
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
                """, vm -> vm.call("m", "stop"));
    }

    /// Host variables, saved and not, and a saved host array.
    private static Seed host() {
        var engine = Engine.builder()
                .declareClass(SaveFixtures.Item.class)
                .declareHostArray("speeds", ScriptType.F32)
                .saveHostArray("speeds")
                .build();
        Consumer<Vm> host = vm -> {
            vm.hostArray("speeds").bind(2, new float[] {Float.NaN, 1.5f, 9f});
            vm.defineVariable("player.gold", ScriptType.I32, 12);
            vm.defineVariable("player.name", ScriptType.STRING, "Aria");
            vm.defineVariable("hero", ScriptType.of(SaveFixtures.Item.class), new SaveFixtures.Item(3));
        };
        return Seed.of(engine, host, null, _ -> {});
    }

    /// Codec values shared and nullable, and enum constants.
    private static Seed javaValues() {
        return script("""
                var held = item(1);
                var same = held;
                var equal = item(1);
                var items = [held, item(2), equal];
                var direction = Direction.NORTH;
                var directions = [Direction.NORTH, Direction.SOUTH];
                var missing: Item? = null;
                """, _ -> {});
    }

    /// Coroutines (milestone 10 design 6.1): suspended at a deadline, inside a range loop and inside a loop over a
    /// map with a hole, joined to another, an owner waiting for its owned child, which finished holding its result
    /// while the owner's starting module was disabled, and handles to a finished and a cancelled coroutine.
    private static Seed coroutines() {
        var library = Source.of("lib.script", """
                export coroutine fn child(n: i32) -> List<i32> {
                    wait next;
                    return [n, n + 1];
                }
                export coroutine fn parent() {
                    let items = wait child(2);
                    print("${items.length}");
                }
                """);
        var game = Source.of("m.script", """
                import lib;
                var scores = ["a": 1, "b": 2, "c": 3];
                coroutine fn quick() -> i32 { return 1; }
                coroutine fn sleeper() { wait 3.0; }
                coroutine fn counter() {
                    for i in 0..4 {
                        wait next;
                    }
                }
                coroutine fn visit() {
                    for name, score in scores {
                        wait next;
                    }
                }
                coroutine fn joiner(other: Coroutine) { wait other; }
                scores.remove("a");
                var walking = start visit();
                var counting = start counter();
                var slow = start sleeper();
                var joining = start joiner(slow);
                var owner = start lib.parent();
                var finished = start quick();
                var cancelled = start sleeper();
                cancelled.cancel();
                """);
        return Seed.ofSources(SaveDeterminismTest.engine(), _ -> {}, List.of(library, game), vm -> {
            vm.disableModule("m");
            vm.advance(1f / 60);
        });
    }

    private static Seed script(String text, Consumer<Vm> afterLoading) {
        return Seed.of(SaveDeterminismTest.engine(), _ -> {}, text, afterLoading);
    }

    /// A seed and what made it: a VM of its engine that its host prepared, with its module, if any, loaded.
    static final class Seed {

        private final byte[] bytes;
        private final Engine engine;
        private final Consumer<Vm> host;
        private final List<Source> sources;

        private Seed(byte[] bytes, Engine engine, Consumer<Vm> host, List<Source> sources) {
            this.bytes = bytes;
            this.engine = engine;
            this.host = host;
            this.sources = sources;
        }

        static Seed of(Engine engine, Consumer<Vm> host, @Nullable String text, Consumer<Vm> afterLoading) {
            return ofSources(
                    engine, host, text == null ? List.of() : List.of(Source.of("m.script", text)), afterLoading);
        }

        static Seed ofSources(Engine engine, Consumer<Vm> host, List<Source> sources, Consumer<Vm> afterLoading) {
            var vm = engine.newVm(_ -> {});
            host.accept(vm);
            vm.loadAll(sources);
            afterLoading.accept(vm);
            return new Seed(vm.save(), engine, host, sources);
        }

        /// Returns the save; the caller must not change it.
        byte[] bytes() {
            return bytes;
        }

        /// Returns the engine of the VM saved.
        Engine engine() {
            return engine;
        }

        /// Returns what the host declared on the VM before loading the module, and declares again on a VM
        /// restoring the seed.
        Consumer<Vm> host() {
            return host;
        }

        /// Returns the module, or none.
        List<Source> sources() {
            return sources;
        }
    }
}
