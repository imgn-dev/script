package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.HostValuesFixtures.MonsterDef;
import be.imgn.script.HostValuesFixtures.Stats;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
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
            export fn score() -> i32 { return 3; }
            export fn name() -> string { return "Iryna"; }
            export fn title() -> string? { return null; }
            export fn nick() -> Option<string> { return None; }
            export fn known() -> Option<string> { return Some("Dmytro"); }
            export fn alias() -> Option<string?> { return Some(null); }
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

    @Test
    void anExactResultRefusesADroppedValue() {
        assertMatch("score", Runnable.class);
        assertExactMismatch(
                "score",
                Runnable.class,
                "cannot call function 'score' of module 'game' through java.lang.Runnable: its method run returns "
                        + "void, and the function a value of type 'i32', which it would drop");
    }

    @Test
    void anExactResultRefusesANullableOrOptionResultForAMethodReturningItsValue() {
        assertMatch("title", Naming.class);
        assertExactMismatch(
                "title",
                Naming.class,
                "cannot call function 'title' of module 'game' through " + Naming.class.getName()
                        + ": the result of type 'string?' can be or hold null as java.lang.String");
        assertMatch("nick", Naming.class);
        assertExactMismatch(
                "nick",
                Naming.class,
                "cannot call function 'nick' of module 'game' through " + Naming.class.getName()
                        + ": the result of type 'Option<string>' can be or hold null as java.lang.String");
        assertExactMismatch(
                "strongest",
                StrongestOrNull.class,
                "cannot call function 'strongest' of module 'game' through " + StrongestOrNull.class.getName()
                        + ": the result of type 'Option<MonsterDef>' can be or hold null as "
                        + MonsterDef.class.getName());
    }

    @Test
    void anExactResultRefusesAnOptionOfANullableValueThroughAnOptional() {
        assertMatch("alias", MaybeNaming.class);
        assertExactMismatch(
                "alias",
                MaybeNaming.class,
                "cannot call function 'alias' of module 'game' through " + MaybeNaming.class.getName()
                        + ": the result of type 'Option<string?>' loses a null as "
                        + "java.util.Optional<java.lang.String>: its Some(null) crosses as an empty Optional");
        assertThat(vm.function("game", "alias", MaybeNaming.class).get()).isEmpty();
    }

    @Test
    void anExactResultAcceptsAResultThatReachesTheHostWhole() {
        for (var name : List.of("cost", "heal", "strongest", "name", "known", "tick")) {
            var functionalInterface = switch (name) {
                case "cost" -> IntUnaryOperator.class;
                case "heal" -> Heal.class;
                case "strongest" -> Strongest.class;
                case "name" -> Naming.class;
                case "known" -> MaybeNaming.class;
                default -> Runnable.class;
            };
            assertThat(module.exactFunctionMismatch(name, functionalInterface)).isEmpty();
        }
        assertThat(module.exactFunctionMismatch("cost", IntSupplier.class))
                .contains("cannot call function 'cost' of module 'game' through java.util.function.IntSupplier: "
                        + "its method getAsInt takes 0 parameters, and the function 1");
    }

    /// A method inherited from a generic interface takes and returns the types the interface gives it, on both
    /// paths, rather than their erasures: no `ClassCastException` reaches the host.
    @Test
    void aTypeVariableOfAHostMethodIsResolvedAgainstTheInterface() {
        assertMatch("name", Naming.class);
        assertThat(vm.function("game", "name", Naming.class).get()).isEqualTo("Iryna");
        assertThat(vm.function("game", "known", Naming.class).get()).isEqualTo("Dmytro");
        assertThat(vm.function("game", "nick", Naming.class).get()).isNull();
        assertMismatch(
                "cost",
                IntNaming.class,
                "cannot call function 'cost' of module 'game' through " + IntNaming.class.getName()
                        + ": parameter 1 ('level') of type 'i32' must be int, not java.lang.Integer");
        assertMismatch(
                "known",
                Counting.class,
                "cannot call function 'known' of module 'game' through " + Counting.class.getName()
                        + ": the result: a value of type 'Option<string>' cannot cross as java.lang.Integer: "
                        + "'string' crosses as java.lang.String or Object");
        var pack = List.of(
                new MonsterDef("skeleton", 30, 1L, new Stats(4, 1.5f)),
                new MonsterDef("ghoul", 50, 2L, new Stats(6, 0.5f)));
        assertMatch("strongest", Picking.class);
        assertThat(vm.function("game", "strongest", Picking.class).apply(pack)).contains(pack.get(1));
    }

    /// A raw generic interface reads each type variable as its bound, `Object`: the default forms.
    @Test
    void aRawGenericInterfaceTakesTheDefaultForms() {
        assertThat(vm.function("game", "known", Supplier.class).get()).isEqualTo(Optional.of("Dmytro"));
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

    /// Asserts that the host can take `name` through `functionalInterface`, but not with its result whole: the
    /// exact check reports `message`.
    private void assertExactMismatch(String name, Class<?> functionalInterface, String message) {
        assertThat(module.functionMismatch(name, functionalInterface)).isEmpty();
        assertThat(module.exactFunctionMismatch(name, functionalInterface)).contains(message);
    }

    /// A name, through the method `get` of a generic interface.
    public interface Naming extends Supplier<String> {}

    /// A name that may be left out, through the method `get` of a generic interface.
    public interface MaybeNaming extends Supplier<Optional<String>> {}

    /// A count, through the method `get` of a generic interface.
    public interface Counting extends Supplier<Integer> {}

    /// A name from a number, through the method `apply` of a generic interface.
    public interface IntNaming extends Function<Integer, String> {}

    /// The interface of `strongest`, through the method `apply` of a generic interface.
    public interface Picking extends Function<List<MonsterDef>, Optional<MonsterDef>> {}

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
