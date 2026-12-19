package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.HostValuesFixtures.BooleanArraySupplier;
import be.imgn.script.HostValuesFixtures.Element;
import be.imgn.script.HostValuesFixtures.ElementConsumer;
import be.imgn.script.HostValuesFixtures.ElementFunction;
import be.imgn.script.HostValuesFixtures.ElementNameFunction;
import be.imgn.script.HostValuesFixtures.FloatArraySupplier;
import be.imgn.script.HostValuesFixtures.IntArraySupplier;
import be.imgn.script.HostValuesFixtures.IntListOperator;
import be.imgn.script.HostValuesFixtures.IntListSummer;
import be.imgn.script.HostValuesFixtures.LongArraySupplier;
import be.imgn.script.HostValuesFixtures.MonsterArraySupplier;
import be.imgn.script.HostValuesFixtures.MonsterCounter;
import be.imgn.script.HostValuesFixtures.MonsterDef;
import be.imgn.script.HostValuesFixtures.MonsterFinder;
import be.imgn.script.HostValuesFixtures.MonsterListSupplier;
import be.imgn.script.HostValuesFixtures.NestedArraySupplier;
import be.imgn.script.HostValuesFixtures.NullableMonsterFinder;
import be.imgn.script.HostValuesFixtures.OptionalIntConsumer;
import be.imgn.script.HostValuesFixtures.OptionalIntFunction;
import be.imgn.script.HostValuesFixtures.OptionalLongFunction;
import be.imgn.script.HostValuesFixtures.Stats;
import be.imgn.script.HostValuesFixtures.StringArraySupplier;
import be.imgn.script.HostValuesFixtures.Weather;
import be.imgn.script.internal.runtime.VmInvariants;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.SequencedMap;
import org.junit.jupiter.api.Test;

/// Script values at the host boundary (design 5.19): exported constants and variables the host reads with
/// [Vm#value(String, String)], collections, `Option`s and enums crossing through exported functions, and
/// collections passed to host functions.
class HostValuesTest {

    private static final MonsterDef SKELETON = new MonsterDef("skeleton", 30, 1L << 40, new Stats(4, 1.5f));

    private static final MonsterDef GHOUL = new MonsterDef("ghoul", 50, 7L, new Stats(6, 0.5f));

    private static final String MONSTERS = """
            export enum Element { FIRE, ICE }
            export enum Shape { Round(f32), Square }
            export struct Local { x: i32 }
            export const SKELETON: MonsterDef = MonsterDef {
                name: "skeleton", health: 30, id: 1099511627776i64, stats: Stats { attack: 4, speed: 1.5 } };
            export var all: List<MonsterDef> = [
                SKELETON, MonsterDef { name: "ghoul", health: 50, id: 7i64, stats: Stats { attack: 6, speed: 0.5 } }];
            export var rates: Array<i32> = [3, 1, 4];
            export let ids: List<i64> = [1i64, 9000000000i64];
            export let speeds: List<f32> = [0.5, 2.0];
            export let flags: List<bool> = [true, false];
            export let names: List<string> = ["skeleton", "ghoul"];
            export let grid: List<List<i32>> = [[1, 2], [], [3]];
            export let loot: Map<string, i32> = ["sword": 10, "shield": 5, "axe": 7];
            export let empty: List<i32> = [];
            export const LEVEL: i32 = 3;
            export const SEED: i64 = 9000000000i64;
            export const SPEED: f32 = 2.5;
            export const HARD: bool = true;
            export const TITLE: string = "crypt";
            export let nickname: string? = null;
            export let aliases: List<string?> = ["bones", null];
            export const NOTHING: Option<i32> = None;
            export const SOMETHING: Option<i32> = Some(3);
            export const BIG: Option<i64> = Some(9000000000i64);
            export const BOSS: Option<MonsterDef> = Some(SKELETON);
            export const NO_BOSS: Option<MonsterDef> = None;
            export const WEAKNESS: Element = Element.ICE;
            export const SHAPE: Shape = Shape.Square;
            export const LOCAL: Local = Local { x: 1 };
            export const OUTCOME: Result<i32, string> = Ok(1);
            export var weaknesses: List<Element> = [Element.FIRE, Element.ICE];
            const HIDDEN: i32 = 3;
            var secret: i32 = 4;
            export fn rateArray() -> Array<i32> { return rates; }
            export fn bump() { rates[0] += 10; }
            export fn grow(n: i32) { for i in 0..n { all.add(SKELETON); } }
            export fn idArray() -> Array<i64> { return ids.toArray(); }
            export fn speedArray() -> Array<f32> { return speeds.toArray(); }
            export fn flagArray() -> Array<bool> { return flags.toArray(); }
            export fn nameList() -> List<string> { return names; }
            export fn monsterList() -> List<MonsterDef> { return all; }
            export fn gridList() -> List<List<i32>> { return grid; }
            export fn doubled(values: List<i32>) -> List<i32> {
                var result: List<i32> = [];
                for v in values { result.add(v * 2); }
                return result;
            }
            export fn find(name: string) -> Option<MonsterDef> {
                for m in all { if m.name == name { return Some(m); } }
                return None;
            }
            export fn half(value: i32) -> Option<i32> { if value % 2 == 0 { return Some(value / 2); } return None; }
            export fn big(value: i64) -> Option<i64> { if value > 0i64 { return Some(value); } return None; }
            export fn orZero(value: Option<i32>) -> i32 { return match value { Some(v) => v, None => 0 }; }
            export fn element(index: i32) -> Element { if index == 0 { return Element.FIRE; } return Element.ICE; }
            export fn rank(element: Element) -> i32 { return match element { Element.FIRE => 1, Element.ICE => 2 }; }
            export fn shape() -> Shape { return SHAPE; }
            """;

    private final List<String> printed = new ArrayList<>();

    private Engine engine() {
        return Engine.builder()
                .declareStruct(Stats.class)
                .declareStruct(MonsterDef.class)
                .mapEnum(Element.class, "monsters.Element")
                .metering(true)
                .build();
    }

    private Vm monsters() {
        var vm = engine().newVm(printed::add);
        vm.setLimits(ResourceLimits.DEFAULT);
        vm.load(Source.of("monsters.script", MONSTERS));
        return vm;
    }

    @Test
    void exportedConstantsAndVariablesOfEachTypeAreReadInTheirDefaultForms() {
        var vm = monsters();

        assertThat(vm.value("monsters", "LEVEL")).isEqualTo(3);
        assertThat(vm.value("monsters", "SEED")).isEqualTo(9_000_000_000L);
        assertThat(vm.value("monsters", "SPEED")).isEqualTo(2.5f);
        assertThat(vm.value("monsters", "HARD")).isEqualTo(true);
        assertThat(vm.value("monsters", "TITLE")).isEqualTo("crypt");
        assertThat(vm.value("monsters", "nickname")).isNull();
        assertThat(vm.value("monsters", "SKELETON")).isEqualTo(SKELETON);
        assertThat(vm.value("monsters", "all")).isEqualTo(List.of(SKELETON, GHOUL));
        assertThat(vm.value("monsters", "rates")).isEqualTo(List.of(3, 1, 4));
        assertThat(vm.value("monsters", "grid")).isEqualTo(List.of(List.of(1, 2), List.of(), List.of(3)));
        assertThat(vm.value("monsters", "NOTHING")).isEqualTo(Optional.empty());
        assertThat(vm.value("monsters", "SOMETHING")).isEqualTo(Optional.of(3));
        assertThat(vm.value("monsters", "BOSS")).isEqualTo(Optional.of(SKELETON));
        assertThat(vm.value("monsters", "WEAKNESS")).isEqualTo(Element.ICE);
        assertThat(vm.value("monsters", "weaknesses")).isEqualTo(List.of(Element.FIRE, Element.ICE));
        VmInvariants.check(vm);
    }

    /// Each row is a script type, a value of it in source and the same value in its default Java form: the host
    /// reads it from an exported variable, and passes it to an exported function that returns it unchanged.
    @Test
    void everyTypeThatCrossesRoundTripsThroughAnExportedFunction() {
        var skeleton = "MonsterDef { name: \"skeleton\", health: 30, id: 1099511627776i64, "
                + "stats: Stats { attack: 4, speed: 1.5 } }";
        var rows = List.of(
                List.of("i32", "-7", -7),
                List.of("i64", "9000000000i64", 9_000_000_000L),
                List.of("f32", "0.25", 0.25f),
                List.of("bool", "true", true),
                List.of("string", "\"bone\"", "bone"),
                List.of("MonsterDef", skeleton, SKELETON),
                List.of("Stats", "Stats { attack: 1, speed: 2.0 }", new Stats(1, 2.0f)),
                List.of("List<i32>", "[1, 2]", List.of(1, 2)),
                List.of("List<i64>", "[i64.max]", List.of(Long.MAX_VALUE)),
                List.of("Array<string>", "[\"a\", \"b\"]", List.of("a", "b")),
                List.of("List<bool>", "[]", List.of()),
                List.of("List<List<i32>>", "[[1], []]", List.of(List.of(1), List.of())),
                List.of("List<MonsterDef>", "[" + skeleton + "]", List.of(SKELETON)),
                List.of("Option<i32>", "Some(3)", Optional.of(3)),
                List.of("Option<i32>", "None", Optional.empty()),
                List.of("Option<MonsterDef>", "Some(" + skeleton + ")", Optional.of(SKELETON)),
                List.of("Option<string>", "None", Optional.empty()),
                List.of("List<Option<i32>>", "[Some(1), None]", List.of(Optional.of(1), Optional.empty())),
                List.of("Element", "Element.ICE", Element.ICE),
                List.of("List<Element>", "[Element.FIRE]", List.of(Element.FIRE)));
        var vm = engine().newVm(printed::add);
        vm.load(Source.of("monsters.script", "export enum Element { FIRE, ICE }"));

        for (var index = 0; index < rows.size(); index++) {
            var row = rows.get(index);
            var module = "row" + index;
            vm.load(Source.of(
                    module + ".script",
                    "from monsters import Element;\nexport let value: " + row.get(0)
                            + " = " + row.get(1) + ";\nexport fn same(x: " + row.get(0) + ") -> " + row.get(0)
                            + " { return x; }"));

            var expected = row.get(2);
            assertThat(vm.value(module, "value")).as(row.toString()).isEqualTo(expected);
            assertThat(vm.call(module, "same", expected)).as(row.toString()).isEqualTo(expected);
        }
        VmInvariants.check(vm);
    }

    @Test
    void aMapIsReadAsAnUnmodifiableMapInIterationOrder() {
        var vm = monsters();

        SequencedMap<?, ?> loot = vm.value("monsters", "loot", SequencedMap.class);

        assertThat(loot).isEqualTo(Map.of("sword", 10, "shield", 5, "axe", 7));
        assertThat(new ArrayList<Object>(loot.keySet())).containsExactly("sword", "shield", "axe");
        assertThatThrownBy(loot::clear).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void theRequestedClassChoosesTheForm() {
        var vm = monsters();

        assertThat(vm.value("monsters", "LEVEL", Integer.class)).isEqualTo(3);
        assertThat(vm.value("monsters", "SEED", Long.class)).isEqualTo(9_000_000_000L);
        assertThat(vm.value("monsters", "SKELETON", MonsterDef.class)).isEqualTo(SKELETON);
        assertThat(vm.value("monsters", "SKELETON", Record.class)).isEqualTo(SKELETON);
        assertThat(vm.value("monsters", "rates", int[].class)).containsExactly(3, 1, 4);
        assertThat(vm.value("monsters", "ids", long[].class)).containsExactly(1L, 9_000_000_000L);
        assertThat(vm.value("monsters", "speeds", float[].class)).containsExactly(0.5f, 2.0f);
        assertThat(vm.value("monsters", "flags", boolean[].class)).containsExactly(true, false);
        assertThat(vm.value("monsters", "names", String[].class)).containsExactly("skeleton", "ghoul");
        assertThat(vm.value("monsters", "all", MonsterDef[].class)).containsExactly(SKELETON, GHOUL);
        assertThat(vm.value("monsters", "grid", int[][].class)).isDeepEqualTo(new int[][] {{1, 2}, {}, {3}});
        assertThat(vm.value("monsters", "empty", int[].class)).isEmpty();
        assertThat(vm.value("monsters", "SOMETHING", OptionalInt.class)).isEqualTo(OptionalInt.of(3));
        assertThat(vm.value("monsters", "NOTHING", OptionalInt.class)).isEqualTo(OptionalInt.empty());
        assertThat(vm.value("monsters", "BIG", OptionalLong.class)).isEqualTo(OptionalLong.of(9_000_000_000L));
        assertThat((Object) vm.value("monsters", "NO_BOSS", Optional.class)).isEqualTo(Optional.empty());
        assertThat(vm.value("monsters", "WEAKNESS", Element.class)).isEqualTo(Element.ICE);
        assertThat(vm.value("monsters", "WEAKNESS", String.class)).isEqualTo("ICE");
    }

    /// The typed reader never gives `null`: it refuses every form that could, whatever the value is now, and
    /// [Vm#optionalValue(String, String, Class)] reads those of a nullable type and of an `Option` instead.
    @Test
    void aFormThatCanReadNullIsReadAsAnOptional() {
        var vm = monsters();

        assertThat(vm.optionalValue("monsters", "BOSS", MonsterDef.class)).contains(SKELETON);
        assertThat(vm.optionalValue("monsters", "NO_BOSS", MonsterDef.class)).isEmpty();
        assertThat(vm.optionalValue("monsters", "SOMETHING", Integer.class)).contains(3);
        assertThat(vm.optionalValue("monsters", "NOTHING", Integer.class)).isEmpty();
        assertThat(vm.optionalValue("monsters", "nickname", String.class)).isEmpty();
        assertThat(vm.optionalValue("monsters", "TITLE", String.class)).contains("crypt");
        assertThat(vm.value("monsters", "aliases")).isEqualTo(Arrays.asList("bones", null));
        for (var name : List.of("BOSS", "NO_BOSS")) {
            assertThatThrownBy(() -> vm.value("monsters", name, MonsterDef.class))
                    .isExactlyInstanceOf(IllegalArgumentException.class)
                    .hasMessage("cannot read '" + name + "' of module 'monsters' as " + MonsterDef.class.getName()
                            + ": a value of type 'Option<MonsterDef>' can be or hold null in that form; read it with "
                            + "Vm.optionalValue(), or as nullable with Vm.value(module, name)");
        }
        assertThatThrownBy(() -> vm.value("monsters", "nickname", String.class))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("cannot read 'nickname' of module 'monsters' as java.lang.String: a value of "
                        + "type 'string?' can be or hold null in that form");
        assertThatThrownBy(() -> vm.value("monsters", "aliases", String[].class))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("cannot read 'aliases' of module 'monsters' as java.lang.String[]: a value of "
                        + "type 'List<string?>' can be or hold null in that form");
        assertThatThrownBy(() -> vm.optionalValue("monsters", "missing", String.class))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("module 'monsters' exports no constant or variable 'missing'");
        assertThatThrownBy(() -> vm.optionalValue("monsters", "BOSS", String.class))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("cannot read 'BOSS' of module 'monsters': a value of type "
                        + "'Option<MonsterDef>' cannot cross as java.lang.String");
    }

    /// [Vm#values(String, String, Class)] reads a list or an array as an unmodifiable list of the class given.
    @Test
    void aCollectionIsReadAsAListOfTheClassGiven() {
        var vm = monsters();

        var all = vm.values("monsters", "all", MonsterDef.class);

        assertThat(all).containsExactly(SKELETON, GHOUL);
        assertThatThrownBy(all::clear).isInstanceOf(UnsupportedOperationException.class);
        assertThat(vm.values("monsters", "rates", Integer.class)).containsExactly(3, 1, 4);
        assertThat(vm.values("monsters", "names", String.class)).containsExactly("skeleton", "ghoul");
        assertThat(vm.values("monsters", "weaknesses", Element.class)).containsExactly(Element.FIRE, Element.ICE);
        assertThat(vm.values("monsters", "weaknesses", String.class)).containsExactly("FIRE", "ICE");
        assertThat(vm.values("monsters", "grid", int[].class))
                .hasSize(3)
                .first()
                .isEqualTo(new int[] {1, 2});
        assertThat(vm.values("monsters", "empty", Integer.class)).isEmpty();
    }

    @Test
    void readingAListFailsClearly() {
        var vm = monsters();

        assertThatThrownBy(() -> vm.values("monsters", "missing", MonsterDef.class))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("module 'monsters' exports no constant or variable 'missing': the host reads exported "
                        + "constants and variables only");
        assertThatThrownBy(() -> vm.values("monsters", "all", String.class))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("cannot read 'all' of module 'monsters': a value of type 'List<MonsterDef>' cannot "
                        + "cross as java.lang.String[]: struct 'MonsterDef' crosses as one of its records "
                        + MonsterDef.class.getName() + ", or Object");
        assertThatThrownBy(() -> vm.values("monsters", "LEVEL", Integer.class))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("cannot read 'LEVEL' of module 'monsters': a value of type 'i32' cannot cross as "
                        + "java.lang.Integer[]: 'i32' crosses as int, java.lang.Integer or Object");
        assertThatThrownBy(() -> vm.values("monsters", "rates", int.class))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("cannot read a value as the primitive class int");
        assertThatThrownBy(() -> vm.values("monsters", "aliases", String.class))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("a value of type 'List<string?>' can be or hold null in that form");
    }

    @Test
    void anUnmappedEnumIsReadAsTheNameOfItsVariant() {
        var vm = Engine.create().newVm(printed::add);
        vm.load(Source.of("weather.script", "export enum Sky { CLEAR, CLOUDY }\nexport var sky = Sky.CLOUDY;"));

        assertThat(vm.value("weather", "sky")).isEqualTo("CLOUDY");
        assertThatThrownBy(() -> vm.value("weather", "sky", Weather.class))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("cannot read 'sky' of module 'weather'");
    }

    @Test
    void aReadValueIsACopy() {
        var vm = monsters();
        var rates = vm.value("monsters", "rates", int[].class);
        List<?> list = vm.value("monsters", "rates", List.class);
        List<?> all = vm.value("monsters", "all", List.class);

        vm.call("monsters", "bump");
        vm.call("monsters", "grow", 2);

        assertThat(rates).containsExactly(3, 1, 4);
        assertThat(list).isEqualTo(List.of(3, 1, 4));
        assertThat(all).hasSize(2);
        assertThat(vm.value("monsters", "rates", int[].class)).containsExactly(13, 1, 4);
        assertThat(vm.value("monsters", "all", MonsterDef[].class)).hasSize(4);
        assertThatThrownBy(() -> list.clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> all.remove(0)).isInstanceOf(UnsupportedOperationException.class);
        VmInvariants.check(vm);
    }

    @Test
    void aLargeCollectionCrosses() {
        var vm = monsters();
        vm.call("monsters", "grow", 10_000);

        var all = vm.value("monsters", "all", MonsterDef[].class);
        var returned = vm.function("monsters", "monsterList", MonsterListSupplier.class)
                .get();

        assertThat(all).hasSize(10_002);
        assertThat(all[10_001]).isEqualTo(SKELETON);
        assertThat(returned).hasSize(10_002).endsWith(SKELETON);
        VmInvariants.check(vm);
    }

    @Test
    void readingFailsClearly() {
        var vm = monsters();

        assertThatThrownBy(() -> vm.value("dungeon", "LEVEL"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("no module named 'dungeon' is installed");
        assertThatThrownBy(() -> vm.value("monsters", "missing"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("module 'monsters' exports no constant or variable 'missing': the host reads exported "
                        + "constants and variables only");
        assertThatThrownBy(() -> vm.value("monsters", "HIDDEN"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("module 'monsters' exports no constant or variable 'HIDDEN': the host reads exported "
                        + "constants and variables only");
        assertThatThrownBy(() -> vm.value("monsters", "secret"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("'secret' of module 'monsters' is not exported: the host reads exported constants and "
                        + "variables only");
        assertThatThrownBy(() -> vm.value("monsters", "bump"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("'bump' of module 'monsters' is a function: read a constant or a variable, or call the "
                        + "function with Vm.call() or Vm.function()");
        assertThatThrownBy(() -> vm.value("monsters", "Element"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("'Element' of module 'monsters' is a type: read a constant or a variable");
        assertThatThrownBy(() -> vm.value("monsters", "LEVEL", int.class))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("cannot read a value as the primitive class int: read it as its box, such as "
                        + "Integer.class for an i32");
        assertThatThrownBy(() -> vm.value("monsters", "LEVEL", String.class))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("cannot read 'LEVEL' of module 'monsters': a value of type 'i32' cannot cross as "
                        + "java.lang.String: 'i32' crosses as int, java.lang.Integer or Object");
        assertThatThrownBy(() -> vm.value("monsters", "SHAPE"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("cannot read 'SHAPE' of module 'monsters': a value of type 'Shape'");
        assertThatThrownBy(() -> vm.value("monsters", "LOCAL"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("struct 'Local' has no record");
        assertThatThrownBy(() -> vm.value("monsters", "OUTCOME"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("cannot cross");
        assertThatThrownBy(() -> vm.value("monsters", "rates", long[].class))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("cannot read 'rates' of module 'monsters': a value of type 'Array<i32>' "
                        + "cannot cross as long[]");
        assertThatThrownBy(() -> vm.value("monsters", "loot", int[].class))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("cannot read 'loot' of module 'monsters'");
    }

    @Test
    void aModuleWithAHierarchicalNameIsRead() {
        var vm = Engine.builder()
                .mapEnum(Element.class, "monsters.undead.Element")
                .build()
                .newVm(printed::add);
        vm.load(Source.of(
                "monsters/undead.script",
                "export enum Element { FIRE, ICE }\nexport let weak: List<Element> = [Element.FIRE];"));

        assertThat(vm.value("monsters.undead", "weak")).isEqualTo(List.of(Element.FIRE));
    }

    @Test
    void aValueIsReadAfterAReloadAndAfterARestore() {
        var vm = monsters();
        vm.call("monsters", "bump");

        vm.reload(List.of(Source.of(
                "monsters.script", MONSTERS.replace("export const LEVEL: i32 = 3;", "export const LEVEL: i32 = 4;"))));

        assertThat(vm.value("monsters", "rates", int[].class)).containsExactly(13, 1, 4);
        assertThat(vm.value("monsters", "LEVEL")).isEqualTo(4);

        var bytes = vm.save();
        var engine = engine();
        var restored = engine.newVm(printed::add);
        restored.restore(
                SavedVm.parse(bytes),
                engine.compileAll(List.of(Source.of("monsters.script", MONSTERS)), restored.definitions()));

        assertThat(restored.value("monsters", "rates", int[].class)).containsExactly(13, 1, 4);
        assertThat(restored.value("monsters", "LEVEL")).isEqualTo(3);
        VmInvariants.check(restored);
    }

    @Test
    void exportedFunctionsReturnCollectionsAsCopies() {
        var vm = monsters();

        var rates = vm.function("monsters", "rateArray", IntArraySupplier.class);
        var first = rates.get();
        vm.call("monsters", "bump");

        assertThat(first).containsExactly(3, 1, 4);
        assertThat(rates.get()).containsExactly(13, 1, 4);
        assertThat(vm.function("monsters", "idArray", LongArraySupplier.class).get())
                .containsExactly(1L, 9_000_000_000L);
        assertThat(vm.function("monsters", "speedArray", FloatArraySupplier.class)
                        .get())
                .containsExactly(0.5f, 2.0f);
        assertThat(vm.function("monsters", "flagArray", BooleanArraySupplier.class)
                        .get())
                .containsExactly(true, false);
        assertThat(vm.function("monsters", "nameList", StringArraySupplier.class)
                        .get())
                .containsExactly("skeleton", "ghoul");
        assertThat(vm.function("monsters", "monsterList", MonsterArraySupplier.class)
                        .get())
                .containsExactly(SKELETON, GHOUL);
        var list = vm.function("monsters", "monsterList", MonsterListSupplier.class)
                .get();
        assertThat(list).containsExactly(SKELETON, GHOUL);
        assertThatThrownBy(() -> list.add(GHOUL)).isInstanceOf(UnsupportedOperationException.class);
        assertThat(vm.function("monsters", "gridList", NestedArraySupplier.class)
                        .get())
                .isDeepEqualTo(new int[][] {{1, 2}, {}, {3}});
        assertThat(vm.call("monsters", "nameList")).isEqualTo(List.of("skeleton", "ghoul"));
        VmInvariants.check(vm);
    }

    @Test
    void exportedFunctionsTakeCollections() {
        var vm = monsters();

        var doubled = vm.function("monsters", "doubled", IntListOperator.class);

        assertThat(doubled.apply(List.of(1, 2, 3))).containsExactly(2, 4, 6);
        assertThat(doubled.apply(List.of())).isEmpty();
        assertThat(vm.call("monsters", "doubled", List.of(5))).isEqualTo(List.of(10));
        assertThatThrownBy(() -> vm.call("monsters", "doubled", List.of("five")))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must be an Integer for type 'i32', not java.lang.String");
        VmInvariants.check(vm);
    }

    @Test
    @SuppressWarnings("NullAway")
    void aNullCollectionArgumentIsRefused() {
        var vm = monsters();
        var doubled = vm.function("monsters", "doubled", IntListOperator.class);

        assertThatThrownBy(() -> doubled.apply(null))
                .isExactlyInstanceOf(NullPointerException.class)
                .hasMessageContaining("argument 1 ('values') of function 'doubled' of module 'monsters' is null");
        VmInvariants.check(vm);
    }

    @Test
    void anOptionCrossesAsTheJavaTypeTheHostDeclares() {
        var vm = monsters();

        assertThat(vm.function("monsters", "find", MonsterFinder.class).find("ghoul"))
                .contains(GHOUL);
        assertThat(vm.function("monsters", "find", MonsterFinder.class).find("lich"))
                .isEmpty();
        assertThat(vm.function("monsters", "find", NullableMonsterFinder.class).find("skeleton"))
                .isEqualTo(SKELETON);
        assertThat(vm.function("monsters", "find", NullableMonsterFinder.class).find("lich"))
                .isNull();
        assertThat(vm.function("monsters", "half", OptionalIntFunction.class).apply(4))
                .hasValue(2);
        assertThat(vm.function("monsters", "half", OptionalIntFunction.class).apply(3))
                .isEmpty();
        assertThat(vm.function("monsters", "big", OptionalLongFunction.class).apply(9_000_000_000L))
                .hasValue(9_000_000_000L);
        assertThat(vm.function("monsters", "big", OptionalLongFunction.class).apply(-1L))
                .isEmpty();
        assertThat(vm.function("monsters", "orZero", OptionalIntConsumer.class).apply(OptionalInt.of(7)))
                .isEqualTo(7);
        assertThat(vm.function("monsters", "orZero", OptionalIntConsumer.class).apply(OptionalInt.empty()))
                .isZero();
        assertThat(vm.call("monsters", "find", "ghoul")).isEqualTo(Optional.of(GHOUL));
        assertThat(vm.call("monsters", "orZero", Optional.of(5))).isEqualTo(5);
        assertThat(vm.call("monsters", "orZero", Optional.empty())).isEqualTo(0);
    }

    @Test
    void anEnumWithoutFieldsCrossesAsItsJavaEnumOrItsName() {
        var vm = monsters();

        assertThat(vm.function("monsters", "element", ElementFunction.class).apply(0))
                .isEqualTo(Element.FIRE);
        assertThat(vm.function("monsters", "element", ElementNameFunction.class).apply(1))
                .isEqualTo("ICE");
        assertThat(vm.function("monsters", "rank", ElementConsumer.class).apply(Element.ICE))
                .isEqualTo(2);
        assertThat(vm.call("monsters", "rank", Element.FIRE)).isEqualTo(1);
        assertThat(vm.call("monsters", "rank", "ICE")).isEqualTo(2);
        assertThatThrownBy(() -> vm.call("monsters", "rank", "WIND"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("WIND");
        assertThatThrownBy(() -> vm.call("monsters", "shape"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage(
                        "function 'shape' cannot be called from the host: its type 'Shape' cannot cross to the host; "
                                + "call it with Vm.console(), or see the VM's state with Vm.inspect()");
    }

    @Test
    void hostFunctionsTakeCollectionsAsCopies() throws ReflectiveOperationException {
        var received = new ArrayList<Object>();
        var vm = engine().newVm(printed::add);
        vm.setLimits(ResourceLimits.DEFAULT);
        vm.defineFunction("count", MonsterCounter.class, monsters -> {
            received.add(monsters);
            return monsters.length;
        });
        vm.defineFunction("total", IntListSummer.class, values -> {
            received.add(values);
            return values.stream().mapToInt(Integer::intValue).sum();
        });
        vm.defineFunction(
                "sum",
                MethodHandles.lookup()
                        .findStatic(HostValuesTest.class, "sum", MethodType.methodType(int.class, int[].class)));
        vm.load(Source.of("monsters.script", MONSTERS));
        vm.load(Source.of("host.script", """
                import monsters;
                export var counted = count(monsters.all.toArray());
                export var none = count([]);
                export var summed = sum(monsters.rates);
                export var totalled = total([1, 2, 3]);
                """));

        vm.call("monsters", "grow", 1);

        assertThat(vm.value("host", "counted")).isEqualTo(2);
        assertThat(vm.value("host", "none")).isEqualTo(0);
        assertThat(vm.value("host", "summed")).isEqualTo(8);
        assertThat(vm.value("host", "totalled")).isEqualTo(6);
        assertThat(received.get(2)).isEqualTo(List.of(1, 2, 3));
        assertThat((MonsterDef[]) received.getFirst()).containsExactly(SKELETON, GHOUL);
        VmInvariants.check(vm);
    }

    @Test
    void aHostFunctionTakesAListThroughAnInterfaceOnly() {
        var vm = engine().newVm(printed::add);
        var raw = MethodHandles.identity(List.class);

        assertThatThrownBy(() -> vm.defineFunction("raw", raw))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("host function 'raw' cannot take a parameter of the Java type java.util.List "
                        + "(parameter 1): a list needs its element type, which only the method of a host interface "
                        + "declares");
    }

    /// An engine's host function takes a collection in every VM of the engine, and a script that replaces a host
    /// function taking a collection takes it as script code does.
    @Test
    void anEnginesHostFunctionTakesACollectionAndAScriptReplacesIt() {
        var engine = Engine.builder()
                .defineFunction(
                        "total",
                        IntListSummer.class,
                        values -> values.stream().mapToInt(Integer::intValue).sum())
                .build();
        var vm = engine.newVm(printed::add);
        vm.defineFunction("scaled", IntListSummer.class, values -> 10 * values.size());
        vm.load(Source.of("user.script", """
                export fn run() -> i32 { return total([1, 2, 3]) + scaled([4, 5]); }
                print(run());
                """));
        vm.permitReplacement("scaled", "mods");
        vm.load(Source.of("mods.script", """
                export global fn scaled(values: List<i32>) -> i32 { return 100 * values.length; }
                """));

        assertThat(vm.call("user", "run")).isEqualTo(206);
        assertThat(printed).containsExactly("26");
        var other = engine.newVm(printed::add);
        other.load(Source.of("other.script", "export fn run() -> i32 { return total([]) + total([7]); }"));
        assertThat(other.call("other", "run")).isEqualTo(7);
        VmInvariants.check(vm);
    }

    // Package-private, not private, because only its method handle uses it.
    static int sum(int[] values) {
        var sum = 0;
        for (var value : values) {
            sum += value;
        }
        return sum;
    }
}
