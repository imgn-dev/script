package be.imgn.script.benchmarks;

import be.imgn.script.Engine;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.Vm;
import java.util.ArrayList;
import java.util.List;

/// The realistic state of the save and reload benchmarks: ten modules of twenty variables each, which hold
/// 5,000 entities in a `List` of a struct of ten scalars, three `Map<string, i32>` of 1,000 entries, 200 capturing
/// function values, 100 subscriptions whose handlers capture, and 20 Java objects ([Token]).
///
/// The modules' initialisers leave every collection empty; [#populate(Vm)] fills them through the modules'
/// exported functions. So a VM in which the modules are only installed holds the same modules with an empty state,
/// which the benchmarks use to tell the cost of the state from the cost of the modules. The module `rules` is
/// imported by three modules (`world`, `economy`, `quests`); [#editedRules()] is its edited version, which the
/// reload benchmark installs.
///
/// A transaction benchmark adds an opted-in host array of 200 KB, `terrain` ([#declareTerrain], [#bindTerrain]),
/// which every transaction copies: the save and reload benchmarks leave it out, so that they keep measuring the
/// state they measured before it.
final class RealisticState {

    /// The number of entities in `world.entities`.
    static final int ENTITIES = 5_000;

    /// The number of entries of each of the three maps of `economy`.
    static final int MAP_ENTRIES = 1_000;

    /// The number of capturing function values in `quests.callbacks`.
    static final int CALLBACKS = 200;

    /// The number of subscriptions to the event `tick`, kept in `quests.subscriptions`.
    static final int SUBSCRIPTIONS = 100;

    /// The number of [Token]s in `inventory.tokens`.
    static final int TOKENS = 20;

    /// The cells of the host array `terrain`: 51,200 `i32`s, 200 KB.
    static final int TERRAIN_CELLS = 51_200;

    /// The number of variables of each module.
    static final int VARIABLES_PER_MODULE = 20;

    /// The number of `i32` variables that only fill the modules up to twenty variables each.
    static final int FILLERS = 192;

    /// The bytes of one entity's ten scalars as a save writes them: three `i32`s and five `f32`s of four bytes, and
    /// two `bool`s of one.
    static final int ENTITY_SCALAR_BYTES = 34;

    private static final String RULES = """
            export fn speed(level: i32) -> f32 {
                return f32(level) * 0.5;
            }

            export fn reward(level: i32) -> i32 {
                return level * 3;
            }
            """;

    private static final String EDITED_RULES = """
            export fn speed(level: i32) -> f32 {
                return f32(level) * 0.25;
            }

            export fn reward(level: i32) -> i32 {
                return level * 4;
            }
            """;

    private static final String WORLD = """
            import rules;

            export struct Entity {
                id: i32, level: i32, health: i32,
                x: f32, y: f32, z: f32, vx: f32, vy: f32,
                alive: bool, hostile: bool
            }

            var entities: List<Entity> = [];
            var hurts = 0;

            export fn populate(count: i32) {
                for i in 0..count {
                    let level = i % 50;
                    entities.add(Entity {
                        id: i, level: level, health: 100 - level,
                        x: f32(i) * 0.5, y: f32(i % 100), z: 1.5, vx: rules.speed(level), vy: -0.25,
                        alive: i % 7 != 0, hostile: i % 3 == 0
                    });
                }
            }

            export fn clearEntities() {
                entities.clear();
            }

            export fn hurt(index: i32) {
                entities[index].health -= 1;
            }

            export fn countHurt() {
                hurts += 1;
            }
            """;

    private static final String ECONOMY = """
            import rules;

            var prices: Map<string, i32> = [:];
            var stock: Map<string, i32> = [:];
            var demand: Map<string, i32> = [:];

            export fn populate(count: i32) {
                for i in 0..count {
                    let key = "item${i}";
                    prices[key] = rules.reward(i % 40);
                    stock[key] = i % 17;
                    demand[key] = i % 5;
                }
            }
            """;

    private static final String QUESTS = """
            import rules;

            var callbacks: List<fn(i32) -> i32> = [];
            var subscriptions: List<Subscription> = [];
            var progress = 0;

            export fn populate(callbackCount: i32, subscriptionCount: i32) {
                for i in 0..callbackCount {
                    let bonus = i + rules.reward(1);
                    callbacks.add(fn(x) => x + bonus);
                }
                for i in 0..subscriptionCount {
                    let weight = i;
                    subscriptions.add(events.tick.subscribe(fn(dt) => { progress += weight; }));
                }
            }
            """;

    private static final String INVENTORY = """
            var tokens: List<Token> = [];

            export fn populate(count: i32) {
                for i in 0..count {
                    tokens.add(new Token(i));
                }
            }
            """;

    private static final List<String> PLAIN_MODULES = List.of("combat", "ai", "weather", "crafting", "journal");

    private RealisticState() {}

    /// Returns a builder of the benchmarks' engine: the class [Token] and the event `tick(f32)` declared.
    static Engine.Builder engineBuilder() {
        return Scripts.builder().declareClass(Token.class).declareEvent("tick", ScriptType.F32);
    }

    /// Returns `builder` with the opted-in host array `terrain` of `i32` declared.
    static Engine.Builder declareTerrain(Engine.Builder builder) {
        return builder.declareHostArray("terrain", ScriptType.I32).saveHostArray("terrain");
    }

    /// Binds the host array `terrain` of `vm` to a new array of [#TERRAIN_CELLS] cells.
    static void bindTerrain(Vm vm) {
        var cells = new int[TERRAIN_CELLS];
        for (var index = 0; index < cells.length; index++) {
            cells[index] = index;
        }
        vm.hostArray("terrain").bind(cells.length, cells);
    }

    /// Returns the sources of the ten modules.
    static List<Source> sources() {
        var sources = new ArrayList<Source>();
        sources.add(module("rules", RULES));
        sources.add(module("world", WORLD));
        sources.add(module("economy", ECONOMY));
        sources.add(module("quests", QUESTS));
        sources.add(module("inventory", INVENTORY));
        for (var name : PLAIN_MODULES) {
            sources.add(module(name, ""));
        }
        return List.copyOf(sources);
    }

    /// Returns the edited version of the module `rules`: the bodies of its two functions changed.
    static Source editedRules() {
        return module("rules", EDITED_RULES);
    }

    /// Returns a new VM of `engine` in which the ten modules are loaded, their state empty.
    static Vm loaded(Engine engine) {
        var vm = engine.newVm(_ -> {});
        vm.loadAll(sources());
        return vm;
    }

    /// Fills the collections of the modules loaded in `vm`.
    static void populate(Vm vm) {
        vm.call("world", "populate", ENTITIES);
        vm.call("economy", "populate", MAP_ENTRIES);
        vm.call("quests", "populate", CALLBACKS, SUBSCRIPTIONS);
        vm.call("inventory", "populate", TOKENS);
    }

    /// The source of the module `name`: `text`, then `i32` variables up to twenty. A variable of `text` is a line
    /// that starts with `var`.
    private static Source module(String name, String text) {
        var declared =
                (int) text.lines().filter(line -> line.startsWith("var ")).count();
        var builder = new StringBuilder(text);
        for (var index = declared; index < VARIABLES_PER_MODULE; index++) {
            builder.append("var filler")
                    .append(index)
                    .append(" = ")
                    .append(index)
                    .append(";\n");
        }
        return Source.of(name + ".script", builder.toString());
    }
}
