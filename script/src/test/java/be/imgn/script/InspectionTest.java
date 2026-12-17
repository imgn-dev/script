package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import be.imgn.script.Inspection.Definition;
import be.imgn.script.Inspection.Kind;
import be.imgn.script.internal.inspect.InspectionText;
import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntBinaryOperator;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.EnumSource;

/// `Vm.inspect()` (milestone 9 design 2): the definitions of each installed module and the global ones, each kind
/// with its type, flags and owner; the inspection text of every kind of value (2.2); the handlers in dispatch order;
/// the faults and the enabled flag; and the refusal during a save. No script code runs.
@ParameterizedClass
@EnumSource(Metering.class)
class InspectionTest {

    /// Coroutines that wait for each kind of thing; their lines are part of the tests.
    private static final String QUESTS = """
            export coroutine fn ask(n: i32) -> i32 {
                wait next;
                return n * 10;
            }
            coroutine fn sleeper() {
                wait 1.5;
            }
            var ready = false;
            coroutine fn patient() {
                wait until ready;
            }
            coroutine fn asker() {
                let answer = wait ask(4);
                print("answer ${answer}");
            }
            coroutine fn joiner(other: Coroutine) {
                wait other;
            }
            coroutine fn ticker() {
                wait next;
                wait next;
            }
            export fn begin() {
                start sleeper();
                start patient();
                start asker();
                let ticking = start ticker();
                start joiner(ticking);
            }
            """;

    private final Metering metering;
    private final List<String> printed = new ArrayList<>();

    InspectionTest(Metering metering) {
        this.metering = metering;
    }

    @Test
    void scalarsAreWrittenInTheirTextFormAndStringsQuoted() {
        var vm = newVm();
        vm.load(Source.of("values.script", """
                var count = -3;
                var ratio = 0.1;
                var nothing = 0.0 / 0.0;
                var negativeZero = -0.0;
                var ready = true;
                var label = "a\\tb \\"c\\" \\$d \\u{1B}";
                var absent: string? = null;
                var spot = vec2(1.0, 2.5);
                var turn = quat(0.0, 0.0, 0.6, 0.8);
                """));

        assertThat(valuesOf(vm.inspect(), "values"))
                .containsExactly(
                        "count: i32 = -3",
                        "ratio: f32 = 0.1",
                        "nothing: f32 = NaN",
                        "negativeZero: f32 = -0.0",
                        "ready: bool = true",
                        "label: string = \"a\\tb \\\"c\\\" \\$d \\u{1B}\"",
                        "absent: string? = null",
                        "spot: vec2 = vec2(1.0, 2.5)",
                        "turn: quat = quat(0.0, 0.0, 0.6, 0.8)");
    }

    @Test
    void structsAndSumTypesAreWrittenAsTheirConstruction() {
        var vm = newVm();
        vm.load(Source.of("shapes.script", """
                struct Point { x: i32, y: i32 }
                struct Segment { first: Point, last: Point }
                enum Shape { Circle { radius: f32 }, Square(f32), Dot }
                enum Outcome { Heal(i32), Miss }
                var segment = Segment { first: Point { x: 1, y: 2 }, last: Point { x: 3, y: 4 } };
                var round = Shape.Circle { radius: 1.0 };
                var square = Shape.Square(2.0);
                var dot = Shape.Dot;
                var heal = Outcome.Heal(5);
                var miss = Outcome.Miss;
                var found: Option<i32> = Some(3);
                var missing: Option<Point> = None;
                var done: Result<i32, string> = Ok(1);
                var failed: Result<i32, string> = Err("lost");
                var empty: Result<(), i32> = Ok();
                """));

        assertThat(valuesOf(vm.inspect(), "shapes"))
                .containsExactly(
                        "segment: Segment = Segment { first: Point { x: 1, y: 2 }, last: Point { x: 3, y: 4 } }",
                        "round: Shape = Shape.Circle { radius: 1.0 }",
                        "square: Shape = Shape.Square(2.0)",
                        "dot: Shape = Shape.Dot",
                        "heal: Outcome = Outcome.Heal(5)",
                        "miss: Outcome = Outcome.Miss",
                        "found: Option<i32> = Some(3)",
                        "missing: Option<Point> = None",
                        "done: Result<i32, string> = Ok(1)",
                        "failed: Result<i32, string> = Err(\"lost\")",
                        "empty: Result<(), i32> = Ok()");
    }

    @Test
    void collectionsShowTheirFirstHundredEntriesAndSixteenLevels() {
        var vm = newVm();
        vm.load(Source.of("bags.script", """
                struct Slot { item: string, count: i32 }
                var scores = [1, 2, 3];
                var fixed: Array<f32> = [0.5, 1.5];
                var stock = ["sword": 10, "shield": 5];
                var none: List<i32> = [];
                var nobody: Map<string, i32> = [:];
                var slots = [Slot { item: "rope", count: 2 }];
                var shapes: List<Option<i32>> = [Some(1), None];
                var many: List<i32> = [];
                var deep = [[[[[[[[[[[[[[[[[[7]]]]]]]]]]]]]]]]]];
                for i in 0..250 {
                    many.add(i);
                }
                stock.remove("sword");
                stock["bow"] = 1;
                """));

        var values = valuesOf(vm.inspect(), "bags");

        assertThat(values.subList(0, 7))
                .containsExactly(
                        "scores: List<i32> = [1, 2, 3]",
                        "fixed: Array<f32> = [0.5, 1.5]",
                        "stock: Map<string, i32> = [\"shield\": 5, \"bow\": 1]",
                        "none: List<i32> = []",
                        "nobody: Map<string, i32> = [:]",
                        "slots: List<Slot> = [Slot { item: \"rope\", count: 2 }]",
                        "shapes: List<Option<i32>> = [Some(1), None]");
        var hundred = new StringBuilder("many: List<i32> = [0");
        for (var index = 1; index < 100; index++) {
            hundred.append(", ").append(index);
        }
        assertThat(values.get(7)).isEqualTo(hundred + ", … 150 more]");
        assertThat(values.get(8)).endsWith(" = " + "[".repeat(16) + "…" + "]".repeat(16));
    }

    /// Lists sharing their storages nest into more entries than any text holds: the text stops at its total of
    /// entries, each collection still closed and saying how many entries it leaves out, and at its total of
    /// characters, cut there.
    @Test
    void aValuesTextHasATotalOfEntriesAndCharacters() {
        var vm = newVm();
        if (metering == Metering.METERED) {
            vm.setLimits(ResourceLimits.NONE);
        }
        vm.load(Source.of("m.script", """
                struct Node { v: i32, kids: List<Node> }
                var root = Node { v: 0, kids: [] };
                var nest: List<List<List<List<List<i32>>>>> = [];
                var long = "a";
                for i in 0..15 {
                    long = long + long;
                }
                var a: List<i32> = [];
                var b: List<List<i32>> = [];
                var c: List<List<List<i32>>> = [];
                var d: List<List<List<List<i32>>>> = [];
                for i in 0..100 { a.add(i); }
                for i in 0..100 { b.add(a); }
                for i in 0..100 { c.add(b); }
                for i in 0..100 { d.add(c); }
                for i in 0..100 { nest.add(d); }
                for i in 0..20 {
                    var kids: List<Node> = [];
                    for j in 0..100 {
                        kids.add(root);
                    }
                    root = Node { v: i, kids: kids };
                }
                """));

        var inspection = vm.inspect();

        var nest = moduleDefinition(inspection, "m", "nest").value().orElseThrow();
        assertThat(nest).startsWith("[[[[[0, 1, 2").endsWith(", … 99 more]");
        assertThat(nest.split(", ")).hasSizeLessThanOrEqualTo(InspectionText.MAX_TOTAL_ENTRIES + 10);
        var root = moduleDefinition(inspection, "m", "root").value().orElseThrow();
        assertThat(root).startsWith("Node { v: 19, kids: [Node { v: 18, ").endsWith(" more] }");
        assertThat(root.length()).isLessThanOrEqualTo(InspectionText.MAX_CHARACTERS + 1);
        var text = moduleDefinition(inspection, "m", "long").value().orElseThrow();
        assertThat(text)
                .hasSize(InspectionText.MAX_CHARACTERS + 1)
                .startsWith("\"aaa")
                .endsWith("a…");
        assertThat(vm.console("m", "nest").text()).isEqualTo(nest);
        assertThat(vm.console("m", "root").text()).isEqualTo(root);
    }

    @Test
    void functionValuesAreNamedByTheirIdentityAndSubscriptionsByTheirEvent() {
        var vm = newVm(builder -> builder.declareEvent("hit", ScriptType.I32));
        vm.load(Source.of("combat.script", """
                fn heal(amount: i32) -> i32 { return amount + 1; }
                fn make() -> fn() -> i32 {
                    let unused = fn() => 1;
                    return fn() => 2;
                }
                var named: fn(i32) -> i32 = heal;
                var made = make();
                var top = fn(x: i32) => x * 2;
                var live = events.hit.subscribe(fn(n) => print("hit"));
                fn react(n: i32) { print("react"); }
                var stopped = events.hit.subscribe(react);
                stopped.cancel();
                """));

        assertThat(valuesOf(vm.inspect(), "combat"))
                .containsExactly(
                        "named: fn(i32) -> i32 = fn combat.heal",
                        "made: fn() -> i32 = fn combat.make.<lambda>#2",
                        "top: fn(i32) -> i32 = fn combat.<module initialiser>.<lambda>#1",
                        "live: Subscription = subscription hit",
                        "stopped: Subscription = subscription cancelled");
    }

    @Test
    void javaObjectsAreWrittenAsTheirScriptClassAndHostArraysWithTheirElements() {
        var vm = newVm(
                builder -> builder.declareClass(SaveFixtures.Item.class).declareHostArray("speeds", ScriptType.F32));
        vm.hostArray("speeds").bind(2, new float[] {1.5f, 2f});
        vm.defineVariable("item", ScriptType.of(SaveFixtures.Item.class), new SaveFixtures.Item(1));
        vm.load(Source.of("party.script", """
                var kept: Item = item;
                var nobody: Item? = null;
                """));

        var inspection = vm.inspect();

        assertThat(valuesOf(inspection, "party")).containsExactly("kept: Item = <Item>", "nobody: Item? = null");
        assertThat(global(inspection, "item"))
                .isEqualTo(new Definition("item", Kind.VARIABLE, "Item", true, null, "<Item>"));
        assertThat(global(inspection, "speeds"))
                .isEqualTo(new Definition("speeds", Kind.HOST_ARRAY, "Array<f32>", true, null, "[1.5, 2.0]"));
    }

    @Test
    void aModuleListsItsVariablesFunctionsTypesAndExportedConstantsWithTheirExportedFlag() {
        var vm = newVm();
        vm.load(Source.of("defs.script", """
                export var level = 1;
                let seed = 7;
                export const LIMIT = 10;
                const SECRET = 3;
                export struct Pair { a: i32, b: i32 }
                enum Mood { Calm, Angry(i32) }
                struct Money {
                    cents: i32,
                    fn dollars(self) -> i32 { return self.cents / 100; }
                }
                export fn pair(a: i32) -> Pair { return Pair { a: a, b: SECRET }; }
                fn mood() -> Mood { return Mood.Calm; }
                """));

        var module = vm.inspect().modules().getFirst();

        assertThat(module.definitions())
                .containsExactly(
                        new Definition("level", Kind.VARIABLE, "i32", true, null, "1"),
                        new Definition("seed", Kind.READ_ONLY_VARIABLE, "i32", false, null, "7"),
                        new Definition("Money.dollars", Kind.FUNCTION, "fn(Money) -> i32", false, null, null),
                        new Definition("pair", Kind.FUNCTION, "fn(i32) -> Pair", true, null, null),
                        new Definition("mood", Kind.FUNCTION, "fn() -> Mood", false, null, null),
                        new Definition("Pair", Kind.STRUCT, "Pair", true, null, null),
                        new Definition("Mood", Kind.ENUM, "Mood", false, null, null),
                        new Definition("Money", Kind.STRUCT, "Money", false, null, null),
                        new Definition("LIMIT", Kind.CONSTANT, "i32", true, null, "10"));
    }

    @Test
    void globalsListEveryKindInDefinitionOrderWithThePublishersAsOwners() {
        var vm = newVm(builder -> builder.declareEvent("hit", ScriptType.I32));
        vm.defineVariable("gold", ScriptType.I32, 5);
        vm.defineReadOnlyVariable("clock.time", ScriptType.F32, 1.5f);
        vm.defineConstant("MAX", ScriptType.STRING, "top");
        vm.defineFunction("add", IntBinaryOperator.class, Integer::sum);
        vm.load(Source.of("waves.script", """
                export global var waveNumber = 1;
                export global const MAX_WAVE = 12;
                export global struct Wave { size: i32 }
                export global enum Tide { Low, High }
                export global fn spawnWave(size: i32) -> i32 { return size; }
                """));

        assertThat(vm.inspect().globals())
                .containsExactly(
                        new Definition("gold", Kind.VARIABLE, "i32", true, null, "5"),
                        new Definition("clock.time", Kind.READ_ONLY_VARIABLE, "f32", true, null, "1.5"),
                        new Definition("MAX", Kind.CONSTANT, "string", true, null, "\"top\""),
                        new Definition("add", Kind.FUNCTION, "fn(i32, i32) -> i32", true, null, null),
                        new Definition("waveNumber", Kind.VARIABLE, "i32", true, "waves", "1"),
                        new Definition("MAX_WAVE", Kind.CONSTANT, "i32", true, "waves", "12"),
                        new Definition("Wave", Kind.STRUCT, "waves.Wave", true, "waves", null),
                        new Definition("Tide", Kind.ENUM, "waves.Tide", true, "waves", null),
                        new Definition("spawnWave", Kind.FUNCTION, "fn(i32) -> i32", true, "waves", null),
                        new Definition("events.hit", Kind.EVENT, "fn(i32)", true, null, null));
    }

    @Test
    void modulesComeInInstallationOrderWithTheirFaultsAndEnabledFlag() {
        var vm = newVm();
        vm.load(Source.of("second.script", "export fn boom(n: i32) -> i32 { return 1 / n; }"));
        vm.load(Source.of("first.script", "var x = 1;"));
        assertThatThrownBy(() -> vm.call("second", "boom", 0)).isInstanceOf(ScriptTrap.class);
        vm.disableModule("first");

        var modules = vm.inspect().modules();

        assertThat(modules)
                .extracting(Inspection.Module::name, Inspection.Module::enabled, Inspection.Module::faultCount)
                .containsExactly(tuple("second", true, 1L), tuple("first", false, 0L));
    }

    @Test
    void handlersAreListedPerEventInDispatchOrder() {
        var vm = newVm(builder -> builder.declareEvent("hit", ScriptType.I32).declareEvent("tick", ScriptType.F32));
        vm.load(Source.of("b.script", """
                on hit(n) { print("b"); }
                fn react(n: i32) { print("react"); }
                var kept = events.hit.subscribe(react);
                var gone = events.hit.subscribe(fn(n) => print("gone"));
                gone.cancel();
                """));
        vm.load(Source.of("a.script", "on tick(dt) { print(\"a\"); }\non hit(n) { print(\"a\"); }"));

        assertThat(vm.inspect().handlers())
                .containsExactly(
                        new Inspection.Handler("hit", "b", "b.on hit#1"),
                        new Inspection.Handler("hit", "b", "b.react"),
                        new Inspection.Handler("hit", "a", "a.on hit#1"),
                        new Inspection.Handler("tick", "a", "a.on tick#1"));
    }

    /// The live coroutines come in start order (milestone 10 design 8), a child that `wait f(args)` started before
    /// its owner, each with its function, the module whose code started it, what it waits for, and the line of its
    /// `wait`; a tick moves them on, and those that ended are gone.
    @Test
    void coroutinesAreListedInStartOrderWithTheirModuleStateAndLocation() {
        var vm = newVm();
        vm.load(Source.of("quests.script", QUESTS));
        vm.load(Source.of("game.script", "import quests;\nexport fn go() { start quests.ask(1); }"));
        vm.call("quests", "begin");
        vm.call("game", "go");

        assertThat(vm.inspect().coroutines())
                .containsExactly(
                        new Inspection.Coroutine("quests.sleeper", "quests", "waiting 1.5 s", "quests.script:6"),
                        new Inspection.Coroutine(
                                "quests.patient", "quests", "waiting until a condition", "quests.script:10"),
                        new Inspection.Coroutine(
                                "quests.ask", "quests", "waiting for the next tick", "quests.script:2"),
                        new Inspection.Coroutine(
                                "quests.asker", "quests", "waiting for quests.ask", "quests.script:13"),
                        new Inspection.Coroutine(
                                "quests.ticker", "quests", "waiting for the next tick", "quests.script:20"),
                        new Inspection.Coroutine(
                                "quests.joiner", "quests", "waiting for quests.ticker", "quests.script:17"),
                        new Inspection.Coroutine("quests.ask", "game", "waiting for the next tick", "quests.script:2"));

        vm.advance(1f);

        assertThat(printed).containsExactly("answer 40");
        assertThat(vm.inspect().coroutines())
                .containsExactly(
                        new Inspection.Coroutine("quests.sleeper", "quests", "waiting 0.5 s", "quests.script:6"),
                        new Inspection.Coroutine(
                                "quests.patient", "quests", "waiting until a condition", "quests.script:10"),
                        new Inspection.Coroutine(
                                "quests.ticker", "quests", "waiting for the next tick", "quests.script:21"),
                        new Inspection.Coroutine(
                                "quests.joiner", "quests", "waiting for quests.ticker", "quests.script:17"));
        vm.cancelCoroutines("quests");
        assertThat(vm.inspect().coroutines()).isEmpty();
    }

    /// A coroutine function is listed as a function, its type written with `coroutine`.
    @Test
    void aCoroutineFunctionIsAFunctionDefinition() {
        var vm = newVm();
        vm.load(Source.of("quests.script", QUESTS));

        var ask = moduleDefinition(vm.inspect(), "quests", "ask");

        assertThat(ask.kind()).isEqualTo(Kind.FUNCTION);
        assertThat(ask.type()).isEqualTo("coroutine fn(i32) -> i32");
        assertThat(ask.exported()).isTrue();
    }

    /// A host function that a coroutine's code calls sees it running, at the `wait` it resumed from; its first run,
    /// inside its `start`, is the starting code's, and lists nothing.
    @Test
    void aCoroutineWhoseCodeRunsIsRunning() {
        var seen = new ArrayList<List<Inspection.Coroutine>>();
        var holder = new Vm[1];
        var vm = newVm(builder -> builder.defineFunction(
                "look", Runnable.class, () -> seen.add(holder[0].inspect().coroutines())));
        holder[0] = vm;
        vm.load(Source.of("probe.script", """
                coroutine fn walk() {
                    look();
                    wait next;
                    look();
                }
                export fn begin() { start walk(); }
                """));

        vm.call("probe", "begin");
        vm.advance(0.5f);

        assertThat(seen)
                .containsExactly(
                        List.of(),
                        List.of(new Inspection.Coroutine("probe.walk", "probe", "running", "probe.script:3")));
        assertThat(vm.inspect().coroutines()).isEmpty();
    }

    /// A coroutine that a reload resets to its start waits for the next tick at its declaration's line.
    @Test
    void aResetCoroutineIsAtItsDeclaration() {
        var vm = newVm();
        vm.load(Source.of("m.script", "coroutine fn walk() {\n    wait 5.0;\n}\nexport fn begin() { start walk(); }"));
        vm.call("m", "begin");

        vm.reload(
                List.of(Source.of(
                        "m.script", "\ncoroutine fn walk() {\n    wait 6.0;\n}\nexport fn begin() { start walk(); }")),
                mismatch -> Resolution.reset());

        assertThat(vm.inspect().coroutines())
                .containsExactly(new Inspection.Coroutine("m.walk", "m", "waiting for the next tick", "m.script:2"));
    }

    @Test
    void inspectingRunsNoScriptCode() {
        var vm = newVm();
        vm.load(Source.of("loud.script", """
                struct Loud {
                    n: i32,
                    fn toString(self) -> string {
                        print("called");
                        return "loud";
                    }
                }
                var loud = Loud { n: 1 };
                """));

        assertThat(valuesOf(vm.inspect(), "loud")).containsExactly("loud: Loud = Loud { n: 1 }");
        assertThat(printed).isEmpty();
    }

    @Test
    void aSaveRefusesTheInspection() {
        var refusals = new ArrayList<String>();
        var holder = new Vm[1];
        var vm = newVm(builder -> builder.declareClass(SaveFixtures.Item.class)
                .declareCodec("item", SaveFixtures.Item.class, new ValueCodec<SaveFixtures.Item>() {
                    @Override
                    public void write(SaveFixtures.Item value, DataOutput output) throws IOException {
                        try {
                            holder[0].inspect();
                        } catch (IllegalStateException expected) {
                            refusals.add(expected.getMessage());
                        }
                        output.writeInt(value.id());
                    }

                    @Override
                    public SaveFixtures.Item read(DataInput input) throws IOException {
                        return new SaveFixtures.Item(input.readInt());
                    }
                })
                .defineFunction("item", SaveFixtures.ItemSource.class, SaveFixtures.Item::new));
        holder[0] = vm;
        vm.load(Source.of("m.script", "var held = item(4);"));

        vm.save();

        assertThat(refusals).containsExactly("the VM cannot be used while it is saved, restored or reloaded");
        assertThat(valuesOf(vm.inspect(), "m")).containsExactly("held: Item = <Item>");
    }

    private Vm newVm() {
        return newVm(builder -> builder);
    }

    private Vm newVm(UnaryOperator<Engine.Builder> configuration) {
        return configuration.apply(metering.builder()).build().newVm(printed::add);
    }

    /// Returns each variable of the module `moduleName` as `name: type = value`.
    private static List<String> valuesOf(Inspection inspection, String moduleName) {
        return inspection.modules().stream()
                .filter(module -> module.name().equals(moduleName))
                .findFirst()
                .orElseThrow()
                .definitions()
                .stream()
                .filter(definition ->
                        definition.kind() == Kind.VARIABLE || definition.kind() == Kind.READ_ONLY_VARIABLE)
                .map(definition -> definition.name() + ": " + definition.type() + " = "
                        + definition.value().orElseThrow())
                .toList();
    }

    private static Definition moduleDefinition(Inspection inspection, String moduleName, String name) {
        return inspection.modules().stream()
                .filter(module -> module.name().equals(moduleName))
                .flatMap(module -> module.definitions().stream())
                .filter(definition -> definition.name().equals(name))
                .findFirst()
                .orElseThrow();
    }

    private static Definition global(Inspection inspection, String name) {
        return inspection.globals().stream()
                .filter(definition -> definition.name().equals(name))
                .findFirst()
                .orElseThrow();
    }
}
