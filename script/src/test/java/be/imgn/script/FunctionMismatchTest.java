package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.HostValuesFixtures.MonsterDef;
import be.imgn.script.HostValuesFixtures.Stats;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.IntBinaryOperator;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;
import java.util.function.IntUnaryOperator;
import java.util.function.LongUnaryOperator;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/// The check of an exported function against a host functional interface without a VM
/// ([CompiledModule#functionMismatch(String, Class)]), by the rules of [Vm#function(String, String, Class)], which
/// throws the same text.
class FunctionMismatchTest {

    private static final Source GAME = Source.of("game.script", """
            export struct Loot { gold: i32 }
            export let LEVEL = 1;
            export fn cost(level: i32) -> i32 { return level * 2; }
            export fn tick() { }
            export fn heal(monster: MonsterDef, amount: i32) -> MonsterDef { return monster; }
            export fn strongest(pack: List<MonsterDef>) -> Option<MonsterDef> {
                var best: Option<MonsterDef> = None;
                for monster in pack {
                    if let Some(b) = best { if monster.health > b.health { best = Some(monster); } }
                    else { best = Some(monster); }
                }
                return best;
            }
            export fn loot() -> Loot { return Loot { gold: 1 }; }
            export coroutine fn patrol() { }
            """);

    private final Engine engine = Engine.builder()
            .declareStruct(Stats.class)
            .declareStruct(MonsterDef.class)
            .build();

    private final List<String> printed = new ArrayList<>();

    private final CompiledModule module = engine.compile(GAME, engine.definitions());

    private final Vm vm = vmWithGame();

    private Vm vmWithGame() {
        var created = engine.newVm(printed::add);
        created.install(module);
        return created;
    }

    @Test
    void aFunctionThatMatchesHasNoMismatch() {
        assertMatch("cost", IntUnaryOperator.class);
        assertMatch("tick", Runnable.class);
        assertMatch("cost", IntConsumer.class);
        assertMatch("heal", Heal.class);
        assertMatch("strongest", Strongest.class);
        assertMatch("strongest", StrongestOrNull.class);
    }

    @Test
    void aWrongParameterTypeNamesTheParameterAndBothTypes() {
        assertMismatch(
                "cost",
                LongUnaryOperator.class,
                "cannot call function 'cost' of module 'game' through java.util.function.LongUnaryOperator: "
                        + "parameter 1 ('level') of type 'i32' must be int, not long");
        assertMismatch(
                "heal",
                HealByName.class,
                "cannot call function 'heal' of module 'game' through " + HealByName.class.getName()
                        + ": parameter 1 ('monster') of type 'MonsterDef' must be its primary record "
                        + MonsterDef.class.getName() + ", not java.lang.String");
        assertMismatch(
                "strongest",
                StrongestByName.class,
                "cannot call function 'strongest' of module 'game' through " + StrongestByName.class.getName()
                        + ": parameter 1 ('pack'): a value of type 'List<MonsterDef>' cannot cross as "
                        + "java.util.List<java.lang.String>: struct 'MonsterDef' crosses as one of its records "
                        + MonsterDef.class.getName() + ", or Object");
    }

    @Test
    void aWrongArityNamesBothCounts() {
        assertMismatch(
                "cost",
                IntBinaryOperator.class,
                "cannot call function 'cost' of module 'game' through java.util.function.IntBinaryOperator: "
                        + "its method applyAsInt takes 2 parameters, and the function 1");
        assertMismatch(
                "heal",
                Supplier.class,
                "cannot call function 'heal' of module 'game' through java.util.function.Supplier: its method get "
                        + "takes 0 parameters, and the function 2");
    }

    @Test
    void aWrongResultNamesBothTypes() {
        assertMismatch(
                "cost",
                IntToFloat.class,
                "cannot call function 'cost' of module 'game' through " + IntToFloat.class.getName()
                        + ": the result of type 'i32' must be int, not float");
        assertMismatch(
                "tick",
                IntSupplier.class,
                "cannot call function 'tick' of module 'game' through java.util.function.IntSupplier: its method "
                        + "getAsInt returns a value, and the function none");
        assertMismatch(
                "strongest",
                StrongestCount.class,
                "cannot call function 'strongest' of module 'game' through " + StrongestCount.class.getName()
                        + ": the result: a value of type 'Option<MonsterDef>' cannot cross as int: "
                        + "'Option<MonsterDef>' crosses as Optional, OptionalInt for Option<i32>, OptionalLong for "
                        + "Option<i64>, or a reference that is null for None when its value is never null");
    }

    @Test
    void aFunctionTheHostCannotCallHasAMismatchWhateverTheInterface() {
        assertMismatch("patrol", Runnable.class, "function 'patrol' is a coroutine: start it from script code");
        assertMismatch(
                "loot",
                Supplier.class,
                "function 'loot' cannot be called from the host: its type 'Loot' has no record; call it with "
                        + "Vm.console(), or see the VM's state with Vm.inspect()");
    }

    @Test
    void aNameThatIsNoExportedFunctionOrAClassThatIsNoHostInterfaceIsRejected() {
        for (var name : List.of("missing", "LEVEL", "Loot")) {
            assertThatThrownBy(() -> module.functionMismatch(name, Runnable.class))
                    .isExactlyInstanceOf(IllegalArgumentException.class)
                    .hasMessage("module 'game' has no exported function '" + name + "'");
        }
        assertThatThrownBy(() -> module.functionMismatch("cost", String.class))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("cannot use java.lang.String as a host interface: it is not an interface");
        assertThatThrownBy(() -> vm.function("game", "cost", String.class))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("cannot use java.lang.String as a host interface: it is not an interface");
    }

    /// Asserts that the host can take `name` through `functionalInterface`, before and after installation.
    private void assertMatch(String name, Class<?> functionalInterface) {
        assertThat(module.functionMismatch(name, functionalInterface)).isEmpty();
        assertThat(vm.function("game", name, functionalInterface)).isInstanceOf(functionalInterface);
    }

    /// Asserts that the host cannot take `name` through `functionalInterface`, with `message`, which
    /// [Vm#function(String, String, Class)] throws too.
    private void assertMismatch(String name, Class<?> functionalInterface, String message) {
        assertThat(module.functionMismatch(name, functionalInterface)).contains(message);
        assertThatThrownBy(() -> vm.function("game", name, functionalInterface))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage(message);
    }

    /// The interface of `heal`.
    public interface Heal {
        MonsterDef heal(MonsterDef monster, int amount);
    }

    /// The interface of `heal`, taking a name in place of the monster.
    public interface HealByName {
        MonsterDef heal(String monster, int amount);
    }

    /// The interface of `strongest`.
    public interface Strongest {
        Optional<MonsterDef> strongest(List<MonsterDef> pack);
    }

    /// The interface of `strongest`, with `null` for `None`.
    public interface StrongestOrNull {
        MonsterDef strongest(List<MonsterDef> pack);
    }

    /// The interface of `strongest`, taking names in place of monsters.
    public interface StrongestByName {
        Optional<MonsterDef> strongest(List<String> pack);
    }

    /// The interface of `strongest`, returning a count.
    public interface StrongestCount {
        int strongest(List<MonsterDef> pack);
    }

    /// An interface with an `i32` parameter and an `f32` result.
    public interface IntToFloat {
        float apply(int value);
    }
}
