package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import be.imgn.script.ArenaFixtures.Hero;
import be.imgn.script.ArenaFixtures.Villain;
import java.lang.invoke.MethodHandles;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/// Objects of declared classes at the host API (milestone 3 design 1.3): global variables, host functions, exported
/// functions and their typed entry points take and return them, and check them as they check built-in values, with
/// `null` only where the type is nullable.
class DeclaredClassesTest {

    private static final String HERO = Hero.class.getName();
    private static final String VILLAIN = Villain.class.getName();

    private final List<String> printed = new ArrayList<>();
    private final Engine engine = Engine.builder().declareClass(Hero.class).build();
    private final Vm vm = engine.newVm(printed::add);
    private final Hero hero = new Hero();

    @Test
    void aVariableOfADeclaredClassHoldsItsObjectForScriptsAndTheHost() {
        var champion = vm.defineVariable("champion", ScriptType.of(Hero.class), hero);
        vm.defineVariable("other", ScriptType.of(Hero.class), new Hero());

        vm.load(Source.of("arena.script", "print(champion == other);\nchampion = other;\nprint(champion == other);"));

        assertThat(printed).containsExactly("false", "true");
        assertThat(champion.get())
                .isNotSameAs(hero)
                .isSameAs(vm.variable("other").get());
        champion.set(hero);
        assertThat(champion.get()).isSameAs(hero);
        assertThat(champion.type()).isEqualTo(ScriptType.of(Hero.class));
    }

    @Test
    void aVariableOfADeclaredClassRejectsNullAndObjectsOfAnotherClass() {
        var villain = new Villain();

        assertThatThrownBy(() -> vm.defineVariable("champion", ScriptType.of(Hero.class), null))
                .isExactlyInstanceOf(NullPointerException.class)
                .hasMessage("initialValue");
        assertThatThrownBy(() -> vm.defineVariable("champion", ScriptType.of(Hero.class), villain))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("the initial value of 'champion' must be an instance of " + HERO
                        + " for type 'Hero', not a " + VILLAIN);
        var champion = vm.defineVariable("champion", ScriptType.of(Hero.class), hero);
        assertThatThrownBy(() -> champion.set(null))
                .isExactlyInstanceOf(NullPointerException.class)
                .hasMessage("value");
        assertThatThrownBy(() -> champion.set(villain))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("the value of 'champion' must be an instance of " + HERO + " for type 'Hero', not a "
                        + VILLAIN);
        assertThatThrownBy(() -> champion.set("Arthur"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("the value of 'champion' must be an instance of " + HERO);
        assertThat(champion.get()).isSameAs(hero);
    }

    /// An anonymous class has no simple name: the message names it by its binary name.
    @Test
    void aValueOfAnAnonymousClassIsRejectedByItsName() {
        var anonymous = new Object() {};
        var anonymousName = anonymous.getClass().getName();
        var gold = vm.defineVariable("gold", ScriptType.I32, 1);
        vm.load(Source.of("arena.script", "export fn crown(hero: Hero) -> Hero { return hero; }"));

        assertThatThrownBy(() -> vm.defineVariable("champion", ScriptType.of(Hero.class), anonymous))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("the initial value of 'champion' must be an instance of " + HERO
                        + " for type 'Hero', not a " + anonymousName);
        assertThatThrownBy(() -> gold.set(anonymous))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("the value of 'gold' must be an Integer for type 'i32', not a " + anonymousName);
        assertThatThrownBy(() -> vm.call("arena", "crown", anonymous))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("argument 1 of function 'crown' must be an instance of " + HERO + " for type 'Hero', not a "
                        + anonymousName);
    }

    @Test
    void nullableVariablesAcceptNull() {
        var champion = vm.defineVariable("champion", ScriptType.of(Hero.class).nullable(), null);
        var title = vm.defineReadOnlyVariable("title", ScriptType.STRING.nullable(), null);

        vm.load(Source.of("arena.script", "print(champion == null);\nprint(title == null);"));
        champion.set(hero);
        title.set("Sir");
        vm.load(Source.of("court.script", "print(champion == null);\nprint(title == \"Sir\");"));

        assertThat(printed).containsExactly("true", "true", "false", "true");
        assertThat(champion.get()).isSameAs(hero);
        assertThat(title.get()).isEqualTo("Sir");
        assertThatThrownBy(() -> title.set(3))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("the value of 'title' must be a String for type 'string?', not an java.lang.Integer");
        champion.set(null);
        title.set(null);
        assertThat(champion.get()).isNull();
        assertThat(title.get()).isNull();
    }

    @Test
    void theTypeOfAClassTheEngineDoesNotDeclareIsRejected() {
        var villainType = ScriptType.of(Villain.class);

        assertThatThrownBy(() -> vm.defineVariable("rival", villainType, new Villain()))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("the type '" + villainType.name() + "' cannot be used: its class is not declared on this "
                        + "engine");
        assertThatThrownBy(() -> vm.defineVariable("rival", villainType.nullable(), null))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageEndingWith("its class is not declared on this engine");
        assertThatThrownBy(() -> vm.defineFunction("rival", MethodHandles.identity(Villain.class)))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("host function 'rival' cannot take a parameter of the Java type " + VILLAIN);
        assertThatThrownBy(() -> vm.snippet("1", VillainSnippet.class))
                .isExactlyInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> engine.compileSnippet("1", villainType, vm.definitions()))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageEndingWith("its class is not declared on this engine");
    }

    @Test
    void constantsAreOfTheFourBuiltInTypes() {
        assertThatThrownBy(() -> vm.defineConstant("champion", ScriptType.of(Hero.class), hero))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("constant 'champion' cannot be of type '"
                        + ScriptType.of(Hero.class).name() + "': a constant is of type i32, i64, f32, bool or string");
        assertThatThrownBy(() -> vm.defineConstant("title", ScriptType.STRING.nullable(), "Sir"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("constant 'title' cannot be of type 'string?': a constant is of type i32, i64, f32, bool "
                        + "or string");
        assertThatThrownBy(() -> Engine.builder().defineConstant("title", ScriptType.STRING.nullable(), "Sir"))
                .isExactlyInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void hostFunctionsTakeAndReturnObjectsOfDeclaredClasses() {
        vm.defineFunction("same", MethodHandles.identity(Hero.class));
        vm.defineFunction("crown", Crown.class, (champion, title) -> {
            printed.add(title);
            return champion;
        });
        vm.defineVariable("champion", ScriptType.of(Hero.class), hero);

        vm.load(Source.of(
                "arena.script", "print(same(champion) == champion);\nprint(crown(champion, \"Sir\") == champion);"));

        assertThat(printed).containsExactly("true", "Sir", "true");
    }

    @Test
    void aHostFunctionReturningNullForADeclaredClassTraps() {
        vm.defineFunction("nobody", MethodHandles.constant(Hero.class, null));

        var trap = catchThrowableOfType(
                ScriptTrap.class, () -> vm.load(Source.of("arena.script", "print(1);\nlet h: Hero = nobody();")));

        assertThat(trap.kind()).isEqualTo(TrapKind.JAVA_RETURNED_NULL);
        assertThat(trap.scriptStackTrace().getFirst())
                .isEqualTo(new ScriptStackFrame("arena", "arena.script", "<module initialiser>", 2));
        assertThat(printed).containsExactly("1");
    }

    @Test
    void anEngineHostFunctionCanUseAClassTheBuilderDeclaredBefore() {
        var declaring = Engine.builder()
                .declareClass(Hero.class)
                .defineFunction("same", MethodHandles.identity(Hero.class))
                .build();
        var other = declaring.newVm(printed::add);
        other.defineVariable("champion", ScriptType.of(Hero.class), hero);

        other.load(Source.of("arena.script", "print(same(champion) == champion);"));

        assertThat(printed).containsExactly("true");
        var builder = Engine.builder();
        assertThatThrownBy(() -> builder.defineFunction("same", MethodHandles.identity(Hero.class)))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("host function 'same' cannot take a parameter of the Java type " + HERO);
    }

    @Test
    void modulesHoldPassAndReturnObjectsOfDeclaredClasses() {
        vm.load(Source.of("arena.script", """
                var champion: Hero? = null;
                export fn crown(hero: Hero) { champion = hero; }
                export fn current() -> Hero? { return champion; }
                export fn pick(first: bool, a: Hero, b: Hero) -> Hero { return if first { a } else { b }; }
                """));
        var other = new Hero();

        assertThat(vm.call("arena", "current")).isNull();
        vm.call("arena", "crown", hero);
        assertThat(vm.call("arena", "current")).isSameAs(hero);
        assertThat(vm.call("arena", "pick", true, hero, other)).isSameAs(hero);
        assertThat(vm.call("arena", "pick", false, hero, other)).isSameAs(other);
        var pick = vm.function("arena", "pick", Pick.class);
        assertThat(pick.pick(false, hero, other)).isSameAs(other);
        var current = vm.function("arena", "current", Current.class);
        assertThat(current.current()).isSameAs(hero);
    }

    @Test
    void callChecksArgumentsOfDeclaredClasses() {
        vm.load(Source.of("arena.script", """
                export fn crown(hero: Hero) -> Hero { return hero; }
                export fn isNobody(hero: Hero?) -> bool { return hero == null; }
                """));

        assertThat(vm.call("arena", "isNobody", (Object) null)).isEqualTo(true);
        assertThat(vm.call("arena", "isNobody", hero)).isEqualTo(false);
        assertThatThrownBy(() -> vm.call("arena", "crown", (Object) null))
                .isExactlyInstanceOf(NullPointerException.class)
                .hasMessage("argument 1");
        assertThatThrownBy(() -> vm.call("arena", "crown", new Villain()))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("argument 1 of function 'crown' must be an instance of " + HERO + " for type 'Hero', not a "
                        + VILLAIN);
    }

    @Test
    void aTypedEntryPointRejectsANullArgumentOfANonNullableClassTypeNamingTheParameter() {
        vm.load(Source.of("arena.script", """
                export fn crown(hero: Hero) -> Hero { return hero; }
                export fn isNobody(hero: Hero?) -> bool { return hero == null; }
                """));
        var crown = vm.function("arena", "crown", Same.class);
        var isNobody = vm.function("arena", "isNobody", IsNobody.class);

        assertThatThrownBy(() -> crown.same(nullHero()))
                .isExactlyInstanceOf(NullPointerException.class)
                .hasMessage("argument 1 ('hero') of function 'crown' of module 'arena' is null, but its type 'Hero' "
                        + "is not nullable");
        assertThat(isNobody.test(nullHero())).isTrue();
        assertThat(isNobody.test(hero)).isFalse();
        assertThat(crown.same(hero)).isSameAs(hero);
    }

    @SuppressWarnings("NullAway")
    private static Hero nullHero() {
        return null;
    }

    /// A host interface taking and returning a declared class.
    public interface Same {
        Hero same(Hero hero);
    }

    /// A host interface with a declared class and a `string` parameter.
    public interface Crown {
        Hero crown(Hero hero, String title);
    }

    /// A host interface taking a declared class that may be `null`.
    public interface IsNobody {
        boolean test(@Nullable Hero hero);
    }

    /// A host interface choosing between two objects of a declared class.
    public interface Pick {
        Hero pick(boolean first, Hero a, Hero b);
    }

    /// A host interface returning a declared class.
    public interface Current {
        Hero current();
    }

    /// A snippet interface returning a class the engine does not declare.
    public interface VillainSnippet {
        Villain get();
    }
}
