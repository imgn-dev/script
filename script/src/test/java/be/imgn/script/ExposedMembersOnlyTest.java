package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.DefinitionsFixtures.Creature;
import be.imgn.script.DefinitionsFixtures.Golem;
import be.imgn.script.DefinitionsFixtures.Mood;
import be.imgn.script.DefinitionsFixtures.Omen;
import be.imgn.script.DefinitionsFixtures.Stats;
import be.imgn.script.DefinitionsFixtures.Temper;
import be.imgn.script.VmDefinitions.ClassDefinition;
import be.imgn.script.VmDefinitions.FieldDefinition;
import be.imgn.script.VmDefinitions.MethodDefinition;
import java.util.List;
import java.util.function.IntSupplier;
import org.junit.jupiter.api.Test;

/// An engine that shows only exposed members (design 5.18): a declared class shows scripts only the members its
/// declaration exposes, by name or as a [java.lang.reflect.Member], and an inherited member only if the declared
/// supertype's declaration exposes it too; structs are not narrowed.
class ExposedMembersOnlyTest {

    @Test
    void anEngineShowsEveryVisibleMemberByDefault() {
        var engine = Engine.builder().declareClass(Creature.class).build();

        assertThat(engine.exposedMembersOnly()).isFalse();
        assertThat(engine.definitions().classes().getFirst().methods())
                .extracting(MethodDefinition::name)
                .containsExactly("census", "companion", "hp", "hurt", "hurt", "name", "secret");
    }

    @Test
    void aDeclarationThatExposesNothingShowsNoMember() {
        var engine = Engine.builder()
                .exposedMembersOnly(true)
                .declareClass(Creature.class)
                .build();

        var creature = engine.definitions().classes().getFirst();

        assertThat(engine.exposedMembersOnly()).isTrue();
        assertThat(creature.name()).isEqualTo("Creature");
        assertThat(creature.constructors()).isEmpty();
        assertThat(creature.methods()).isEmpty();
        assertThat(creature.fields()).isEmpty();
        assertThat(errorsOf(engine, "fn keep(creature: Creature) -> Creature { return creature; }"))
                .isEmpty();
        assertThat(errorsOf(engine, "fn hurt(creature: Creature) { creature.hurt(1); }"))
                .containsExactly("E0230: 'Creature' has no member 'hurt'");
        assertThat(errorsOf(engine, "let creature = new Creature(\"wolf\");"))
                .containsExactly("E0251: 'Creature' cannot be constructed: it has no visible constructor");
    }

    @Test
    void anExposedNameCoversItsOverloadsAndAMemberOnlyItself() throws Exception {
        var single = Creature.class.getMethod("hurt", int.class);
        var engine = Engine.builder()
                .exposedMembersOnly(true)
                .declareClass(Creature.class, creature -> creature.expose("new", "hp", "MAX_HP"))
                .declareClass(Golem.class, golem -> golem.expose("hurt"))
                .build();
        var narrowed = Engine.builder()
                .exposedMembersOnly(true)
                .declareClass(Creature.class, creature -> creature.expose(single))
                .declareClass(Golem.class, golem -> golem.expose("hurt"))
                .build();

        var classes = engine.definitions().classes();

        assertThat(classes.getFirst().constructors()).hasSize(1);
        assertThat(classes.getFirst().methods())
                .extracting(MethodDefinition::name)
                .containsExactly("hp");
        assertThat(classes.getFirst().fields())
                .extracting(FieldDefinition::name)
                .containsExactly("MAX_HP");
        assertThat(classes.getLast().methods())
                .as("hurt through Golem: Creature's declaration does not expose it")
                .isEmpty();
        assertThat(narrowed.definitions().classes())
                .allSatisfy(type -> assertThat(type.methods())
                        .singleElement()
                        .extracting(MethodDefinition::parameterTypes)
                        .isEqualTo(List.of(TypeInfo.Builtin.I32)));
    }

    @Test
    void mappingTheExceptionsOfAMemberThatIsNotExposedIsRefused() {
        var builder = Engine.builder()
                .exposedMembersOnly(true)
                .declareClass(Creature.class, creature -> creature.mapException("hp", IllegalStateException.class));

        assertThatThrownBy(builder::build)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("hp");
    }

    @Test
    void exposingAMemberTheSupertypeDoesNotIsRefused() throws Exception {
        var single = Creature.class.getMethod("hurt", int.class);
        var builder = Engine.builder()
                .exposedMembersOnly(true)
                .declareClass(Creature.class, creature -> creature.expose("hp"))
                .declareClass(Golem.class, golem -> golem.expose(single));

        assertThatThrownBy(builder::build)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("which is not a member scripts could see through that class");
    }

    @Test
    void anInheritedMemberNeedsTheDeclarationsOfBothClasses() {
        var engine = Engine.builder()
                .exposedMembersOnly(true)
                .declareClass(Creature.class, creature -> creature.expose("hurt", "name"))
                .declareClass(Golem.class, golem -> golem.expose("new", "hurt", "hp", "weight"))
                .build();

        var golem = engine.definitions().classes().getLast();

        assertThat(golem.methods()).extracting(MethodDefinition::name).containsExactly("hurt", "hurt", "weight");
        assertThat(errorsOf(
                        engine,
                        "export fn play() -> f32 { let golem = new Golem(); golem.hurt(2, true); "
                                + "return golem.weight(); }"))
                .isEmpty();
        assertThat(errorsOf(engine, "fn name(golem: Golem) -> string { return golem.name(); }"))
                .containsExactly("E0230: 'Golem' has no member 'name'");
        assertThat(errorsOf(engine, "fn hp(golem: Golem) -> i32 { return golem.hp(); }"))
                .containsExactly("E0230: 'Golem' has no member 'hp'");
        assertThat(errorsOf(
                        engine,
                        "fn name(golem: Golem) -> string { let creature: Creature = golem; "
                                + "return creature.name(); }"))
                .as("through the supertype, which exposes it")
                .isEmpty();
    }

    @Test
    void enumConstantsAreExposedByName() {
        var engine = Engine.builder()
                .exposedMembersOnly(true)
                .declareClass(Mood.class, mood -> mood.expose("CALM"))
                .build();

        assertThat(engine.definitions().classes().getFirst().fields())
                .extracting(FieldDefinition::name)
                .containsExactly("CALM");
        assertThat(errorsOf(engine, "let angry = Mood.ANGRY;")).containsExactly("E0230: 'Mood' has no member 'ANGRY'");
    }

    /// [Engine.Builder#declareEnum(Class)] exposes every constant of the enum, so that a struct's record can use it,
    /// and nothing else.
    @Test
    void aDeclaredEnumExposesEveryConstant() {
        var engine = Engine.builder()
                .exposedMembersOnly(true)
                .declareEnum(Mood.class)
                .declareStruct(Temper.class)
                .build();
        var vm = engine.newVm(_ -> {});

        vm.load(Source.of("tempers.script", """
                export let WOLF: Temper = Temper { name: "wolf", mood: Mood.ANGRY };
                export var cat: Temper = Temper { name: "cat", mood: Mood.CALM };
                """));

        var mood = engine.definitions().classes().getFirst();
        assertThat(mood.fields()).extracting(FieldDefinition::name).containsExactlyInAnyOrder("CALM", "ANGRY");
        assertThat(mood.methods()).isEmpty();
        assertThat(vm.value("tempers", "WOLF", Temper.class)).isEqualTo(new Temper("wolf", Mood.ANGRY));
        assertThat(vm.value("tempers", "cat", Temper.class)).isEqualTo(new Temper("cat", Mood.CALM));
        assertThat(errorsOf(engine, "let moods = Mood.values();"))
                .containsExactly("E0230: 'Mood' has no member 'values'");
    }

    /// The configuration of [Engine.Builder#declareEnum(Class, java.util.function.Consumer)] exposes more members,
    /// or hides a constant; an engine that shows every member shows the same.
    @Test
    void aDeclaredEnumIsConfiguredFurther() {
        var hidden = Engine.builder()
                .exposedMembersOnly(true)
                .declareEnum(Mood.class, mood -> mood.hide("ANGRY").expose("valueOf"))
                .build();
        var shown = Engine.builder().declareEnum(Mood.class).build();

        var mood = hidden.definitions().classes().getFirst();

        assertThat(mood.fields()).extracting(FieldDefinition::name).containsExactly("CALM");
        assertThat(mood.methods()).extracting(MethodDefinition::name).containsExactly("valueOf");
        assertThat(shown.definitions().classes().getFirst().fields()).hasSize(2);
        assertThat(shown.definitions().classes().getFirst().methods()).isEmpty();
    }

    /// [Engine.Builder#declareEnum(Class)] takes the `Class<?>` reflection gives, such as a record component's
    /// type, without a cast.
    @Test
    void anEnumFoundByReflectionIsDeclaredWithoutACast() {
        Class<?> componentType = Temper.class.getRecordComponents()[1].getType();

        var engine = Engine.builder()
                .exposedMembersOnly(true)
                .declareEnum(componentType)
                .declareStruct(Temper.class)
                .build();

        var mood = engine.definitions().classes().getFirst();
        assertThat(mood.fields()).extracting(FieldDefinition::name).containsExactlyInAnyOrder("CALM", "ANGRY");
    }

    @Test
    void anEnumWithoutAConstantIsDeclaredWithNone() {
        var engine = Engine.builder().declareEnum(Omen.class).build();

        var omen = engine.definitions().classes().getFirst();
        assertThat(omen.name()).isEqualTo("Omen");
        assertThat(omen.fields()).isEmpty();
        assertThat(errorsOf(engine, "let omen: Omen? = null;")).isEmpty();
    }

    @Test
    void declaringAClassThatIsNoEnumAsAnEnumIsRefused() {
        assertThatThrownBy(() -> Engine.builder().declareEnum(Creature.class))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("cannot declare " + Creature.class.getName() + " as an enum: it is not one");
        assertThatThrownBy(() -> Engine.builder().declareEnum(Enum.class))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("cannot declare java.lang.Enum as an enum: it is not one");
    }

    @Test
    void structsAreNotNarrowed() {
        var engine = Engine.builder()
                .exposedMembersOnly(true)
                .declareStruct(Stats.class, "Stats")
                .build();
        var vm = engine.newVm(_ -> {});

        vm.load(Source.of(
                "stats.script",
                "export fn speed() -> i32 { let stats = Stats { hp: 3, speed: 2.0 }; " + "return stats.hp; }"));

        assertThat(vm.function("stats", "speed", IntSupplier.class).getAsInt()).isEqualTo(3);
        assertThat(engine.definitions().structs().getFirst().fields()).hasSize(2);
    }

    @Test
    void exposingAMemberTheClassDoesNotHaveIsRefused() {
        var builder = Engine.builder().exposedMembersOnly(true);

        assertThatThrownBy(() -> builder.declareClass(Creature.class, creature -> creature.expose("fly")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("'fly'");
        assertThat(builder.declareClass(Golem.class).build().definitions().classes())
                .extracting(ClassDefinition::name)
                .containsExactly("Golem");
    }

    /// Returns the errors of compiling `text` as a module on `engine`, as `code: message`.
    private static List<String> errorsOf(Engine engine, String text) {
        try {
            var _ = engine.compile(Source.of("probe.script", text), engine.definitions());
            return List.of();
        } catch (CompilationException failure) {
            return failure.diagnostics().stream()
                    .map(diagnostic -> diagnostic.code() + ": " + diagnostic.message())
                    .toList();
        }
    }
}
