package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.HostValuesFixtures.MonsterDef;
import be.imgn.script.HostValuesFixtures.Stats;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/// The exported constants a host reads from a compiled module without a VM ([CompiledModule#value(String, Class)]),
/// in the forms and with the refusals of [Vm#value(String, String, Class)], which reads the same values.
class CompiledModuleValueTest {

    private static final Source BALANCE = Source.of("balance/hero.script", """
            export enum Element { FIRE, ICE }
            export const HEALTH: i32 = 30;
            export const SEED: i64 = 9000000000i64;
            export const SPEED: f32 = 1.5;
            export const HARD: bool = true;
            export const TITLE: string = "Oksana";
            export const HERO: MonsterDef = MonsterDef {
                name: "hero", health: HEALTH, id: SEED, stats: Stats { attack: 4, speed: SPEED } };
            export const BOSS: Option<MonsterDef> = Some(HERO);
            export const NO_BOSS: Option<MonsterDef> = None;
            export const WEAKNESS: Element = Element.ICE;
            export const NONE: List<i32> = [];
            export const DOUBLE = fn(x: i32) => x * 2;
            export let level = 1;
            export var gold = 0;
            export fn heal(amount: i32) -> i32 { return amount; }
            """);

    private static final MonsterDef HERO = new MonsterDef("hero", 30, 9_000_000_000L, new Stats(4, 1.5f));

    private final Engine engine = Engine.builder()
            .declareStruct(Stats.class)
            .declareStruct(MonsterDef.class)
            .build();

    private final CompiledModule module = engine.compile(BALANCE, engine.definitions());

    @Test
    void readsEachScalarAndAStructAsAVmDoes() {
        assertThat(module.value("HEALTH", Integer.class)).isEqualTo(30);
        assertThat(module.value("SEED", Long.class)).isEqualTo(9_000_000_000L);
        assertThat(module.value("SPEED", Float.class)).isEqualTo(1.5f);
        assertThat(module.value("HARD", Boolean.class)).isTrue();
        assertThat(module.value("TITLE", String.class)).isEqualTo("Oksana");
        assertThat(module.value("HERO", MonsterDef.class)).isEqualTo(HERO);
        assertThat(module.value("WEAKNESS", String.class)).isEqualTo("ICE");
        assertThat((Object) module.value("BOSS", Optional.class)).isEqualTo(Optional.of(HERO));
        assertThat(module.value("HEALTH", Object.class)).isEqualTo(30);
        assertThat(module.value("NONE", int[].class)).isEmpty();
        assertThat((List<?>) module.value("NONE", List.class)).isEmpty();

        var vm = engine.newVm(_ -> {});
        vm.install(module);
        for (var name : List.of("HEALTH", "SEED", "SPEED", "HARD", "TITLE", "HERO", "WEAKNESS", "BOSS")) {
            assertThat(module.value(name, Object.class)).isEqualTo(vm.value("balance.hero", name, Object.class));
        }
    }

    @Test
    void readsAnOptionalConstantAsAnOptional() {
        assertThat(module.optionalValue("BOSS", MonsterDef.class)).contains(HERO);
        assertThat(module.optionalValue("NO_BOSS", MonsterDef.class)).isEmpty();
        assertThat(module.optionalValue("HEALTH", Integer.class)).contains(30);
        assertThatThrownBy(() -> module.value("BOSS", MonsterDef.class))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("cannot read 'BOSS' of module 'balance.hero' as " + MonsterDef.class.getName()
                        + ": a value of type 'Option<MonsterDef>' can be or hold null in that form; read it with "
                        + "CompiledModule.optionalValue()");
    }

    @Test
    void refusesWhatIsNoConstantSayingWhatItIs() {
        assertRefused(
                "level",
                "'level' of module 'balance.hero' is a module variable, declared with let: it has a value only in a "
                        + "VM where the module is installed; read it with Vm.value()");
        assertRefused(
                "gold",
                "'gold' of module 'balance.hero' is a module variable, declared with var: it has a value only in a "
                        + "VM where the module is installed; read it with Vm.value()");
        assertRefused(
                "heal",
                "'heal' of module 'balance.hero' is a function: only a constant is read without a VM; check the "
                        + "function with functionMismatch()");
        assertRefused("Element", "'Element' of module 'balance.hero' is a type: only a constant is read without a VM");
        assertRefused(
                "missing",
                "module 'balance.hero' exports no constant 'missing': the host reads exported constants only");
    }

    @Test
    @SuppressWarnings("NullAway")
    void refusesAFormTheValueCannotTakeAndAPrimitiveClass() {
        assertThatThrownBy(() -> module.value("HEALTH", String.class))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("cannot read 'HEALTH' of module 'balance.hero': a value of type 'i32' cannot cross as "
                        + "java.lang.String: 'i32' crosses as int, java.lang.Integer or Object");
        assertThatThrownBy(() -> module.value("DOUBLE", Object.class))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("cannot read 'DOUBLE' of module 'balance.hero': a value of type ");
        assertThatThrownBy(() -> module.value("HEALTH", int.class))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("cannot read a value as the primitive class int: read it as its box, such as "
                        + "Integer.class for an i32");
        assertThatThrownBy(() -> module.value("HEALTH", null)).isExactlyInstanceOf(NullPointerException.class);
    }

    private void assertRefused(String name, String message) {
        assertThatThrownBy(() -> module.value(name, Object.class))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage(message);
        assertThatThrownBy(() -> module.optionalValue(name, Object.class))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage(message);
    }
}
