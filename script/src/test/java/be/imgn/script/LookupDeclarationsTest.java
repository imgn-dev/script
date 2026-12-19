package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.VmDefinitions.ClassDefinition;
import be.imgn.script.VmDefinitions.StructDefinition;
import be.imgn.script.internal.java.LookupFixtures;
import be.imgn.script.internal.java.LookupFixtures.Coin;
import be.imgn.script.testsuite.ScriptField;
import java.lang.invoke.MethodHandles;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/// Types the host opens to scripts through a lookup given to the engine builder (design 5.15,
/// [Engine.Builder#lookup(MethodHandles.Lookup)]): private nested records, enums, classes and interfaces of this
/// class, and the types of a package the module does not export. Public, so that [Base] is a public class.
public class LookupDeclarationsTest {

    private static final MethodHandles.Lookup LOOKUP = MethodHandles.lookup();

    private static final String GAME = """
            export fn harder(hit: Hit, by: i32) -> Hit { return Hit { damage: hit.damage + by, target: hit.target }; }
            export fn damageOf(hit: Hit) -> i32 { return hit.damage; }
            export fn all() -> List<Hit> { return [Hit { damage: 1, target: "a" }, Hit { damage: 2, target: "b" }]; }
            export fn spell() -> Spell {
                return Spell { name: "bolt", element: Element.ICE, hit: Hit { damage: 9, target: "orc" } };
            }
            export let FIRST: Hit = Hit { damage: 5, target: "gate" };
            export let ALL: List<Hit> = all();
            export var last: Hit = Hit { damage: 0, target: "" };
            export fn remember(hit: Hit) { last = hit; }
            """;

    private final List<String> printed = new ArrayList<>();

    /// Creates the test; public, as the class is.
    public LookupDeclarationsTest() {}

    @Test
    void aPrivateRecordCrossesBothWays() {
        var vm = gameVm();

        assertThat(vm.call("game", "harder", new Hit(2, "orc"), 3)).isEqualTo(new Hit(5, "orc"));
        assertThat(vm.call("game", "spell")).isEqualTo(new Spell("bolt", Element.ICE, new Hit(9, "orc")));
        assertThat(vm.value("game", "FIRST", Hit.class)).isEqualTo(new Hit(5, "gate"));
        assertThat(vm.call("game", "all")).isEqualTo(List.of(new Hit(1, "a"), new Hit(2, "b")));
        assertThat(vm.values("game", "ALL", Hit.class)).containsExactly(new Hit(1, "a"), new Hit(2, "b"));
        assertThat(vm.value("game", "ALL", Hit[].class)).containsExactly(new Hit(1, "a"), new Hit(2, "b"));
    }

    @Test
    void aPrivateInterfaceCallsAnExportedFunction() {
        var vm = gameVm();

        var strike = vm.function("game", "damageOf", Strike.class);
        var harder = vm.function("game", "harder", Harder.class);

        assertThat(strike.strike(new Hit(7, "rat"))).isEqualTo(7);
        assertThat(harder.harder(new Hit(1, "rat"), 1)).isEqualTo(new Hit(2, "rat"));
    }

    @Test
    void aPrivateInterfaceImplementsAHostFunction() {
        var engine = gameEngine();
        var vm = engine.newVm(printed::add);
        vm.defineFunction(
                "total",
                Total.class,
                hits -> hits.stream().mapToInt(Hit::damage).sum());
        vm.defineFunction("boosted", Boost.class, (hit, by) -> new Hit(hit.damage() * by, hit.target()));

        vm.load(Source.of("use.script", """
                print(total([Hit { damage: 1, target: "a" }, Hit { damage: 4, target: "b" }]));
                print(boosted(Hit { damage: 3, target: "c" }, 2).damage);
                """));

        assertThat(printed).containsExactly("5", "6");
    }

    @Test
    void anEngineHostFunctionTakesAPrivateInterface() {
        var vm = Engine.builder()
                .lookup(LOOKUP)
                .declareStruct(Hit.class)
                .defineFunction("total", Total.class, hits -> hits.size())
                .build()
                .newVm(printed::add);

        vm.load(Source.of("use.script", "print(total([Hit { damage: 1, target: \"a\" }]));"));

        assertThat(printed).containsExactly("1");
    }

    @Test
    void aPrivateClassIsUsedThroughItsPublicMembers() {
        var vm = gameVm();

        vm.load(Source.of("golems.script", """
                let golem = new Golem(10);
                golem.health = golem.health - 3;
                print(golem.health);
                print(golem.punch(4).damage);
                print(Golem.made().health);
                print(golem.boosted(fn(v: i32) => v * 2));
                let thing: Golem? = golem;
                print(thing != null);
                fn kind(creature: Creature) {
                    match creature { Golem g => print("golem ${g.health}"), _ => print("other") }
                }
                kind(golem);
                fn element() -> Element { return Element.FIRE; }
                match element() { Element.FIRE => print("fire"), Element.ICE => print("ice") }
                """));

        assertThat(printed).containsExactly("7", "4", "1", "14", "true", "golem 7", "fire");
    }

    @Test
    void exposedMembersOnlyShowsTheExposedMembersOfAPrivateClass() {
        var engine = Engine.builder()
                .exposedMembersOnly(true)
                .lookup(LOOKUP)
                .declareClass(Golem.class, golem -> golem.expose("punch"))
                .declareStruct(Hit.class)
                .build();
        var vm = engine.newVm(printed::add);

        var errors = engine.analyze(Source.of("bad.script", "let g = new Golem(1);"), engine.definitions())
                .diagnostics();
        vm.load(Source.of("ok.script", "fn hit(g: Golem) -> i32 { return g.punch(2).damage; }"));

        assertThat(errors).isNotEmpty();
        assertThat(engine.definitions().classes())
                .extracting(ClassDefinition::name)
                .containsExactly("Golem");
    }

    @Test
    void anEventTakesPrivateTypes() {
        var engine = Engine.builder()
                .lookup(LOOKUP)
                .declareClass(Golem.class)
                .declareStruct(Hit.class)
                .declareEvent("hit", ScriptType.of(Hit.class), ScriptType.of(Golem.class))
                .declareEvent("poke", ScriptType.of(Golem.class))
                .build();
        var vm = engine.newVm(printed::add);
        vm.load(Source.of("events.script", """
                on hit(hit, golem) { print("hit ${hit.damage} ${golem.health}"); }
                on poke(golem) { print("poke ${golem.health}"); }
                export fn poke(golem: Golem) { events.poke.raise(golem); }
                """));

        vm.event("hit", HitEvent.class).raise(new Hit(3, "x"), new Golem(8));
        vm.raise("hit", new Hit(4, "y"), new Golem(9));
        vm.event("poke", PokeEvent.class).poke(new Golem(2));
        vm.call("events", "poke", new Golem(5));

        assertThat(printed).containsExactly("hit 3 8", "hit 4 9", "poke 2", "poke 5");
    }

    @Test
    void aSaveAndAReloadKeepPrivateRecords() {
        var engine = gameEngine();
        var vm = engine.newVm(printed::add);
        vm.load(Source.of("game.script", GAME));
        vm.call("game", "remember", new Hit(6, "bat"));

        var bytes = vm.save();
        var restored = engine.newVm(printed::add);
        restored.restore(
                SavedVm.parse(bytes),
                engine.compileAll(List.of(Source.of("game.script", GAME)), restored.definitions()));
        vm.reload(List.of(Source.of("game.script", GAME + "\nexport fn twice(hit: Hit) -> i32 { return 2; }")));

        assertThat(restored.value("game", "last", Hit.class)).isEqualTo(new Hit(6, "bat"));
        assertThat(vm.value("game", "last", Hit.class)).isEqualTo(new Hit(6, "bat"));
        assertThat(vm.call("game", "twice", new Hit(1, "x"))).isEqualTo(2);
    }

    @Test
    void aGlobalVariableHoldsPrivateTypes() {
        var vm = gameVm();
        var spell = vm.defineVariable(
                "magic.spell", ScriptType.of(Spell.class), new Spell("ward", Element.FIRE, new Hit(1, "self")));
        vm.defineVariable("magic.golem", ScriptType.of(Golem.class), new Golem(4));

        vm.load(Source.of("ward.script", """
                magic.spell = Spell { name: magic.spell.name, element: Element.ICE, hit: magic.spell.hit };
                magic.golem.health = magic.golem.health + 1;
                print(magic.golem.health);
                """));

        assertThat(spell.get()).isEqualTo(new Spell("ward", Element.ICE, new Hit(1, "self")));
        assertThat(printed).containsExactly("5");
    }

    @Test
    void aSnippetReturnsAPrivateRecord() {
        var vm = gameVm();

        assertThat(vm.snippet("Hit { damage: 2, target: \"z\" }", HitSnippet.class)
                        .get())
                .isEqualTo(new Hit(2, "z"));
    }

    @Test
    void functionMismatchChecksAPrivateInterface() {
        var engine = gameEngine();
        var module = engine.compile(Source.of("game.script", GAME), engine.definitions());

        assertThat(module.functionMismatch("damageOf", Strike.class)).isEmpty();
        assertThat(module.functionMismatch("harder", Strike.class)).isPresent();
    }

    @Test
    void theDefinitionsListPrivateTypes() {
        var definitions = gameEngine().definitions();

        assertThat(definitions.structs()).extracting(StructDefinition::name).contains("Hit", "Spell");
        assertThat(definitions.classes()).extracting(ClassDefinition::name).contains("Golem", "Element");
    }

    @Test
    void aPrivateEnumIsMappedToAScriptEnum() {
        var vm =
                Engine.builder().mapEnum(Element.class, "magic.Element").build().newVm(printed::add);
        vm.load(Source.of("magic.script", "export enum Element { FIRE, ICE }\nexport let E = Element.ICE;"));

        assertThat(vm.value("magic", "E")).isEqualTo(Element.ICE);
    }

    @Test
    void aPrivateRecordIsMappedToABuiltInStruct() {
        var vm = Engine.builder()
                .lookup(LOOKUP)
                .mapRecord(Vec.class, "vec3")
                .build()
                .newVm(printed::add);
        vm.load(Source.of("space.script", "export fn up(v: vec3) -> vec3 { return v + vec3(0.0, 1.0, 0.0); }"));

        assertThat(vm.call("space", "up", new Vec(1, 2, 3))).isEqualTo(new Vec(1, 3, 3));
    }

    @Test
    void aPackagePrivateRecordCrossesThroughItsPackagesLookup() {
        var vm = Engine.builder()
                .lookup(LookupFixtures.LOOKUP)
                .declareStruct(LookupFixtures.LOOT, "Loot")
                .declareStruct(Coin.class)
                .build()
                .newVm(printed::add);
        vm.load(Source.of("loot.script", """
                export fn doubled(loot: Loot) -> Loot { return Loot { gold: loot.gold * 2 }; }
                export fn coin(value: i32) -> Coin { return Coin { value: value }; }
                """));

        assertThat(vm.call("loot", "doubled", LookupFixtures.loot(3))).isEqualTo(LookupFixtures.loot(6));
        assertThat(vm.call("loot", "coin", 4)).isEqualTo(new Coin(4));
    }

    @Test
    void aTypeThatIsNotPublicIsRefusedWithoutALookup() {
        assertThatThrownBy(() -> Engine.builder().declareStruct(Hit.class).build())
                .hasMessageContaining(Hit.class.getName())
                .hasMessageContaining("Engine.Builder.lookup");
        assertThatThrownBy(() -> Engine.builder().declareClass(Golem.class))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Engine.Builder.lookup");
        var vm = Engine.builder().build().newVm(printed::add);
        assertThatThrownBy(() -> vm.defineFunction("strike", Strike.class, hit -> 1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("it is not public")
                .hasMessageContaining("Engine.Builder.lookup");
    }

    @Test
    void aLookupThatCannotReachTheTypeIsRefused() {
        assertThatThrownBy(() -> Engine.builder().lookup(LookupFixtures.LOOKUP).declareClass(Golem.class))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("no lookup given to the engine builder can access it");
        assertThatThrownBy(() -> Engine.builder()
                        .lookup(LOOKUP)
                        .declareStruct(LookupFixtures.LOOT)
                        .build())
                .hasMessageContaining("no lookup given to the engine builder can access it");
    }

    @Test
    void aLookupWithoutFullPrivilegeAccessIsRefused() {
        var reduced = LOOKUP.dropLookupMode(MethodHandles.Lookup.PRIVATE);

        assertThatThrownBy(() -> Engine.builder().lookup(reduced))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("full privilege access");
    }

    @Test
    void aClassOpenedThroughALookupCannotExtendAPublicDeclaredClass() {
        assertThatThrownBy(() -> Engine.builder()
                        .lookup(LOOKUP)
                        .declareClass(Base.class)
                        .declareClass(Derived.class)
                        .build())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(Derived.class.getName())
                .hasMessageContaining(Base.class.getName());
    }

    private Engine gameEngine() {
        return Engine.builder()
                .lookup(LOOKUP)
                .declareEnum(Element.class)
                .declareClass(Golem.class)
                .declareClass(Booster.class)
                .declareClass(Creature.class)
                .declareStruct(Hit.class)
                .declareStruct(Spell.class)
                .build();
    }

    private Vm gameVm() {
        var vm = gameEngine().newVm(printed::add);
        vm.load(Source.of("game.script", GAME));
        return vm;
    }

    /// Package-private, as [Golem] and the interfaces scripts call name it.
    record Hit(int damage, String target) {}

    private enum Element {
        FIRE,
        ICE
    }

    private record Spell(String name, Element element, Hit hit) {}

    private record Vec(float x, float y, float z) {}

    private interface Strike {
        int strike(Hit hit);
    }

    private interface Harder {
        Hit harder(Hit hit, int by);
    }

    /// Package-private, as its method is called by scripts only.
    interface Total {
        int total(List<Hit> hits);
    }

    /// Package-private, as its method is called by scripts only.
    interface Boost {
        Hit boost(Hit hit, int by);
    }

    private interface HitEvent {
        void raise(Hit hit, Golem golem);
    }

    private interface PokeEvent {
        void poke(Golem golem);
    }

    private interface HitSnippet {
        Hit get();
    }

    /// A supertype of [Golem], which scripts test against.
    interface Creature {}

    /// Package-private, as [Golem] names it.
    interface Booster {
        int boost(int value);
    }

    /// A class scripts construct: its members must be public for them to see them, and it is package-private, as
    /// scripts alone use them.
    @SuppressWarnings("checkstyle:RedundantModifier")
    static final class Golem implements Creature {

        @ScriptField
        public int health;

        public Golem(int health) {
            this.health = health;
        }

        public static Golem made() {
            return new Golem(1);
        }

        public Hit punch(int damage) {
            return new Hit(damage, "golem");
        }

        public int boosted(Booster booster) {
            return booster.boost(health);
        }
    }

    /// A public class, which scripts reach directly.
    public static class Base {

        /// Creates a base.
        public Base() {}
    }

    private static final class Derived extends Base {}
}
