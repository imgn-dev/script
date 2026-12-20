package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import be.imgn.script.DefinitionsFixtures.Arc;
import be.imgn.script.DefinitionsFixtures.Creature;
import be.imgn.script.DefinitionsFixtures.CreatureHandler;
import be.imgn.script.DefinitionsFixtures.Element;
import be.imgn.script.DefinitionsFixtures.Golem;
import be.imgn.script.DefinitionsFixtures.Handler;
import be.imgn.script.DefinitionsFixtures.Mood;
import be.imgn.script.DefinitionsFixtures.Point;
import be.imgn.script.DefinitionsFixtures.Stats;
import be.imgn.script.VmDefinitions.ClassDefinition;
import be.imgn.script.VmDefinitions.ConstantDefinition;
import be.imgn.script.VmDefinitions.EnumDefinition;
import be.imgn.script.VmDefinitions.EventDefinition;
import be.imgn.script.VmDefinitions.FieldDefinition;
import be.imgn.script.VmDefinitions.FunctionDefinition;
import be.imgn.script.VmDefinitions.HostArrayDefinition;
import be.imgn.script.VmDefinitions.MethodDefinition;
import be.imgn.script.VmDefinitions.StructDefinition;
import be.imgn.script.VmDefinitions.VariableDefinition;
import be.imgn.script.internal.compiler.GeneratedClass;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Member;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.IntBinaryOperator;
import java.util.function.IntSupplier;
import java.util.function.IntUnaryOperator;
import org.junit.jupiter.api.Test;

/// What a [VmDefinitions] lists (design 5.15): every definition of the engine and the host, with its types as the
/// checker sees them, sorted by name, with the host's descriptions, which never change what scripts compile to.
class VmDefinitionsTest {

    private static final TypeInfo I32 = TypeInfo.Builtin.I32;
    private static final TypeInfo F32 = TypeInfo.Builtin.F32;
    private static final TypeInfo BOOL = TypeInfo.Builtin.BOOL;
    private static final TypeInfo STRING = TypeInfo.Builtin.STRING;
    private static final TypeInfo UNIT = TypeInfo.Builtin.UNIT;
    private static final TypeInfo CREATURE = new TypeInfo.JavaClass("Creature", Creature.class);

    private final Engine engine = Engine.builder()
            .defineFunction("dice.roll", IntUnaryOperator.class, sides -> sides, "Rolls a die of that many sides.")
            .defineFunction("add", IntBinaryOperator.class, Integer::sum)
            .defineConstant("rules.maxLevel", ScriptType.I32, 50, "The highest level a hero reaches.")
            .defineConstant("rules.name", ScriptType.STRING, "classic")
            .declareClass(
                    Creature.class,
                    creature -> creature.description("A creature of the world.")
                            .describe("hurt", "Hurts the creature.")
                            .describe("new", "Creates a creature of a kind.")
                            .hide("secret"))
            .declareClass(Golem.class, golem -> golem.describe("weight", "The golem's weight in tons."))
            .declareClass(Mood.class)
            .declareStruct(Stats.class, "Stats", "The stats of a creature.")
            .mapRecord(Point.class, "vec3", "A point in space.")
            .mapEnum(Element.class, "spells.Element", "The element of a spell.")
            .declareEvent("creature.died", List.of(ScriptType.of(Creature.class)), "Raised when a creature dies.")
            .declareEvent("tick", ScriptType.F32)
            .declareHostArray("particles", ScriptType.F32, "The particles' sizes.")
            .declareHostArray("flags", ScriptType.BOOL)
            .build();

    @Test
    void functionsListTheirTypesAndDescriptionsByPath() {
        assertThat(engine.definitions().functions())
                .extracting(
                        FunctionDefinition::name,
                        FunctionDefinition::parameterTypes,
                        FunctionDefinition::resultType,
                        FunctionDefinition::description)
                .containsExactly(
                        tuple("add", List.of(I32, I32), I32, Optional.empty()),
                        tuple("dice.roll", List.of(I32), I32, Optional.of("Rolls a die of that many sides.")));
        assertThat(engine.definitions().functions().getLast().type())
                .isEqualTo(new TypeInfo.FunctionOf(List.of(I32), I32));
        assertThat(engine.definitions().functions().getLast()).hasToString("dice.roll: fn(i32) -> i32");
        assertThat(new TypeInfo.FunctionOf(List.of(I32), UNIT).name()).isEqualTo("fn(i32)");
    }

    @Test
    void constantsListTheirTypesValuesAndDescriptions() {
        assertThat(engine.definitions().constants())
                .extracting(
                        ConstantDefinition::name,
                        ConstantDefinition::type,
                        ConstantDefinition::value,
                        ConstantDefinition::description)
                .containsExactly(
                        tuple("rules.maxLevel", I32, 50, Optional.of("The highest level a hero reaches.")),
                        tuple("rules.name", STRING, "classic", Optional.empty()));
    }

    @Test
    void eventsAndHostArraysListTheirTypes() {
        assertThat(engine.definitions().events())
                .extracting(EventDefinition::name, EventDefinition::parameterTypes, EventDefinition::description)
                .containsExactly(
                        tuple("creature.died", List.of(CREATURE), Optional.of("Raised when a creature dies.")),
                        tuple("tick", List.of(F32), Optional.empty()));
        assertThat(engine.definitions().hostArrays())
                .extracting(
                        HostArrayDefinition::name, HostArrayDefinition::elementType, HostArrayDefinition::description)
                .containsExactly(
                        tuple("flags", BOOL, Optional.empty()),
                        tuple("particles", F32, Optional.of("The particles' sizes.")));
    }

    @Test
    void classesListTheMembersScriptsSeeThroughEach() {
        var classes = engine.definitions().classes();

        assertThat(classes).extracting(ClassDefinition::name).containsExactly("Creature", "Golem", "Mood");
        var creature = classes.getFirst();
        assertThat(creature.javaClass()).isEqualTo(Creature.class);
        assertThat(creature.description()).contains("A creature of the world.");
        assertThat(creature.supertypes()).isEmpty();
        assertThat(creature.constructors())
                .extracting(MethodDefinition::name, MethodDefinition::parameterTypes, MethodDefinition::resultType)
                .containsExactly(tuple("new", List.of(STRING), CREATURE));
        assertThat(creature.constructors().getFirst().description()).contains("Creates a creature of a kind.");
        assertThat(creature.methods())
                .extracting(
                        MethodDefinition::name,
                        MethodDefinition::isStatic,
                        MethodDefinition::parameterTypes,
                        MethodDefinition::resultType)
                .containsExactly(
                        tuple("census", true, List.of(), I32),
                        tuple("companion", false, List.of(), new TypeInfo.NullableOf(CREATURE)),
                        tuple("hp", false, List.of(), I32),
                        tuple("hurt", false, List.of(I32), UNIT),
                        tuple("hurt", false, List.of(I32, BOOL), UNIT),
                        tuple("name", false, List.of(), STRING));
        assertThat(creature.methods())
                .filteredOn(method -> method.name().equals("hurt"))
                .extracting(MethodDefinition::description)
                .containsOnly(Optional.of("Hurts the creature."));
        assertThat(creature.methods().getFirst()).hasToString("static census() -> i32");
        assertThat(creature.methods().get(3)).hasToString("hurt(damage: i32)");
        assertThat(creature.fields())
                .extracting(
                        FieldDefinition::name,
                        FieldDefinition::isStatic,
                        FieldDefinition::type,
                        FieldDefinition::writable)
                .containsExactly(tuple("MAX_HP", true, I32, false));
        assertThat(creature.fields().getFirst()).hasToString("static MAX_HP: i32 (read-only)");
        assertThat(creature.fields().getFirst().writeType()).isEmpty();
    }

    @Test
    void aSubclassListsWhatItInheritsWithItsSupertypesDescriptionsAndJavaOnlyTypes() {
        var golem = engine.definitions().classes().get(1);

        assertThat(golem.supertypes()).containsExactly("Creature");
        assertThat(golem.description()).isEmpty();
        assertThat(golem.constructors())
                .extracting(MethodDefinition::parameterTypes)
                .containsExactly(List.of());
        assertThat(golem.methods())
                .extracting(MethodDefinition::name)
                .containsExactly("companion", "hp", "hurt", "hurt", "name", "preciseWeight", "token", "weight");
        assertThat(golem.methods())
                .filteredOn(
                        method -> method.name().equals("hurt") || method.name().equals("weight"))
                .extracting(MethodDefinition::description)
                .containsExactly(
                        Optional.of("Hurts the creature."),
                        Optional.of("Hurts the creature."),
                        Optional.of("The golem's weight in tons."));
        var resultTypes =
                golem.methods().stream().map(MethodDefinition::resultType).toList();
        assertThat(resultTypes).contains(new TypeInfo.Other("double"));
        assertThat(resultTypes)
                .filteredOn(type -> type instanceof TypeInfo.Opaque)
                .singleElement()
                .isEqualTo(new TypeInfo.Opaque("<opaque java.lang.StringBuilder>", StringBuilder.class));
    }

    @Test
    void enumConstantsAreStaticFields() {
        var mood = engine.definitions().classes().getLast();
        var moodType = new TypeInfo.JavaClass("Mood", Mood.class);

        assertThat(mood.fields())
                .extracting(
                        FieldDefinition::name,
                        FieldDefinition::isStatic,
                        FieldDefinition::type,
                        FieldDefinition::writable)
                .containsExactly(tuple("ANGRY", true, moodType, false), tuple("CALM", true, moodType, false));
    }

    @Test
    void structsListTheirFieldsRecordsAndDescriptions() {
        assertThat(engine.definitions().structs())
                .extracting(StructDefinition::name, StructDefinition::records, StructDefinition::description)
                .containsExactly(
                        tuple("Stats", List.of(Stats.class), Optional.of("The stats of a creature.")),
                        tuple("vec3", List.of(Point.class), Optional.of("A point in space.")));
        assertThat(engine.definitions().structs().getFirst().fields())
                .containsExactly(new StructDefinition.Field("hp", I32), new StructDefinition.Field("speed", F32));
    }

    @Test
    void aStructsDeclarationDescribesItBeforeTheRecordsMappedToIt() {
        var described = Engine.builder()
                .mapRecord(CallbackFixtures.Spot.class, "Place", "From the mapping.")
                .declareStruct(Point.class, "Place", "From the declaration.")
                .build();

        assertThat(described.definitions().structs())
                .extracting(StructDefinition::name, StructDefinition::records, StructDefinition::description)
                .containsExactly(tuple(
                        "Place",
                        List.of(Point.class, CallbackFixtures.Spot.class),
                        Optional.of("From the declaration.")));
    }

    @Test
    void mappedEnumsListTheirVariants() {
        assertThat(engine.definitions().enums())
                .extracting(
                        EnumDefinition::name,
                        EnumDefinition::javaClass,
                        EnumDefinition::variants,
                        EnumDefinition::description)
                .containsExactly(tuple(
                        "spells.Element",
                        Element.class,
                        List.of("FIRE", "ICE"),
                        Optional.of("The element of a spell.")));
    }

    @Test
    void builtInNamespacesFollowTheEngine() {
        assertThat(engine.definitions().builtInNamespaces()).containsExactly("events", "math", "random");
        assertThat(Engine.builder().builtInRandom(false).build().definitions().builtInNamespaces())
                .containsExactly("events", "math");
    }

    @Test
    void aVmListsItsOwnDefinitionsBesideTheEnginesButNotWhatModulesPublish() throws Exception {
        var vm = engine.newVm(_ -> {});
        vm.defineVariable("party.gold", ScriptType.I32, 10, "The party's gold.");
        vm.defineReadOnlyVariable("world.hour", ScriptType.I32, 8);
        vm.defineConstant("rules.bonus", ScriptType.I32, 2, "A bonus.");
        vm.defineFunction("twice", IntUnaryOperator.class, value -> 2 * value, "Doubles.");
        var handle = MethodHandles.lookup().findStatic(Math.class, "abs", MethodType.methodType(int.class, int.class));
        vm.defineFunction("abs", handle, "Absolute value.");
        vm.load(Source.of("lib.script", "export global fn published() -> i32 { return 1; }"));

        var definitions = vm.definitions();

        assertThat(definitions.variables())
                .extracting(
                        VariableDefinition::name,
                        VariableDefinition::type,
                        VariableDefinition::readOnly,
                        VariableDefinition::description)
                .containsExactly(
                        tuple("party.gold", I32, false, Optional.of("The party's gold.")),
                        tuple("world.hour", I32, true, Optional.empty()));
        assertThat(definitions.variables().getLast()).hasToString("read-only world.hour: i32");
        assertThat(definitions.functions())
                .extracting(FunctionDefinition::name, FunctionDefinition::description)
                .containsExactly(
                        tuple("abs", Optional.of("Absolute value.")),
                        tuple("add", Optional.empty()),
                        tuple("dice.roll", Optional.of("Rolls a die of that many sides.")),
                        tuple("twice", Optional.of("Doubles.")));
        assertThat(definitions.constants()).extracting(ConstantDefinition::name).contains("rules.bonus");
        assertThat(engine.definitions().variables()).isEmpty();
        assertThat(engine.definitions().functions())
                .extracting(FunctionDefinition::name)
                .doesNotContain("twice");
    }

    @Test
    void aRedefinitionStatesItsDescriptionAnew() {
        var vm = engine.newVm(_ -> {});
        vm.defineVariable("party.gold", ScriptType.I32, 10, "The party's gold.");
        var before = vm.definitions();

        vm.defineVariable("party.gold", ScriptType.I32, 20, "The gold the party carries.");
        var described = vm.definitions();
        vm.defineVariable("party.gold", ScriptType.I32, 30);

        assertThat(before.variables().getFirst().description()).contains("The party's gold.");
        assertThat(described.variables().getFirst().description()).contains("The gold the party carries.");
        assertThat(vm.definitions().variables().getFirst().description()).isEmpty();
    }

    @Test
    void theEnginesDefinitionsCompileAsANewVmsDo() {
        var definitions = engine.definitions();
        var module = engine.compile(
                Source.of("probe.script", "export fn level() -> i32 { return rules.maxLevel; }"), definitions);
        var vm = engine.newVm(_ -> {});

        vm.install(module);

        assertThat(vm.function("probe", "level", IntSupplier.class).getAsInt()).isEqualTo(50);
        assertThat(definitions).hasToString(engine.definitions().toString());
        assertThatThrownBy(() -> Engine.create().compile(Source.of("x.script", "1;"), definitions))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void descriptionsChangeNeitherTheClassesNorTheSaves() {
        var plainUnits = new TreeMap<String, byte[]>();
        var describedUnits = new TreeMap<String, byte[]>();
        var plain = described(false, plainUnits);
        var described = described(true, describedUnits);
        var source = Source.of("game.script", """
                export enum Element { FIRE, ICE }
                var hurt = 0;
                on creature.died(creature) { hurt += creature.hp(); }
                export fn play(creature: Creature, stats: Stats) -> i32 {
                    creature.hurt(stats.hp);
                    particles[0] = 2.0;
                    return dice.roll(rules.maxLevel) + party.gold + Creature.census();
                }
                """);

        var plainVm = vm(plain, false);
        var describedVm = vm(described, true);
        var plainModule = plain.compile(source, plainVm.definitions());
        var describedModule = described.compile(source, describedVm.definitions());

        assertThat(classBytes(describedModule)).containsExactlyElementsOf(classBytes(plainModule));
        assertThat(describedUnits).containsOnlyKeys(plainUnits.keySet());
        describedUnits.forEach((unit, bytes) -> assertThat(bytes).as(unit).isEqualTo(plainUnits.get(unit)));
        assertThat(saveAfterPlaying(describedVm, describedModule)).isEqualTo(saveAfterPlaying(plainVm, plainModule));
    }

    @Test
    @SuppressWarnings("NullAway")
    void descriptionsAreChecked() {
        var builder = Engine.builder();

        assertThatThrownBy(() -> builder.declareClass(Creature.class, creature -> creature.describe("fly", "Flies.")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("has no public member named 'fly'");
        assertThatThrownBy(() -> builder.defineConstant("x", ScriptType.I32, 1, null))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> builder.declareEvent("e", List.of(), null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void aMemberDescribedExactlyWinsOverTheDescriptionOfItsName() throws ReflectiveOperationException {
        var hurt = Creature.class.getMethod("hurt", int.class);
        var critical = Creature.class.getMethod("hurt", int.class, boolean.class);
        var hp = Creature.class.getMethod("hp");
        var constructor = Creature.class.getConstructor(String.class);
        var maxHp = Creature.class.getField("MAX_HP");
        var classes = Engine.builder()
                .declareClass(
                        Creature.class,
                        creature -> creature.describe("hurt", "Hurts the creature.")
                                .describe(critical, "Hurts the creature.")
                                .describe(critical, "Hurts the creature, twice if critical.")
                                .describe(hp, "The creature's hit points.")
                                .describe(constructor, "Creates a creature of a kind.")
                                .describe(maxHp, "The hit points of a new creature."))
                .declareClass(
                        Golem.class,
                        golem -> golem.describe("hp", "The golem's hit points.").describe(hurt, "Cracks the golem."))
                .build()
                .definitions()
                .classes();

        var creature = classes.getFirst();
        var golem = classes.getLast();

        assertThat(creature.methods())
                .filteredOn(
                        method -> method.name().equals("hurt") || method.name().equals("hp"))
                .extracting(MethodDefinition::toString, MethodDefinition::description)
                .containsExactly(
                        tuple("hp() -> i32", Optional.of("The creature's hit points.")),
                        tuple("hurt(damage: i32)", Optional.of("Hurts the creature.")),
                        tuple(
                                "hurt(damage: i32, critical: bool)",
                                Optional.of("Hurts the creature, twice if critical.")));
        assertThat(creature.constructors().getFirst().description()).contains("Creates a creature of a kind.");
        assertThat(creature.fields().getFirst().description()).contains("The hit points of a new creature.");
        assertThat(golem.methods())
                .filteredOn(
                        method -> method.name().equals("hurt") || method.name().equals("hp"))
                .extracting(MethodDefinition::description)
                .containsExactly(
                        Optional.of("The golem's hit points."),
                        Optional.of("Cracks the golem."),
                        Optional.of("Hurts the creature, twice if critical."));
    }

    /// A method of a generic supertype describes its overrides for the type arguments, as exposing it names them.
    @Test
    void aMethodOfAGenericSupertypeDescribesItsOverrides() throws ReflectiveOperationException {
        var handle = Handler.class.getMethod("handle", Object.class);

        var handler = Engine.builder()
                .declareClass(Creature.class)
                .declareClass(CreatureHandler.class, creatureHandler -> creatureHandler.describe(handle, "Handles."))
                .build()
                .definitions()
                .classes()
                .getLast();

        assertThat(handler.methods())
                .extracting(MethodDefinition::toString, MethodDefinition::description)
                .containsExactly(tuple("handle(creature: Creature)", Optional.of("Handles.")));
    }

    @Test
    @SuppressWarnings("NullAway")
    void describingAMemberRefusesOneThatIsNotAPublicMemberOfTheClass() throws ReflectiveOperationException {
        var builder = Engine.builder();
        var weight = Golem.class.getMethod("weight");
        var privateField = Creature.class.getDeclaredField("hp");
        var superConstructor = Creature.class.getConstructor(String.class);

        assertThatThrownBy(() -> builder.declareClass(Creature.class, creature -> creature.describe(weight, "Weight.")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("is not a member of " + Creature.class.getName());
        assertThatThrownBy(
                        () -> builder.declareClass(Creature.class, creature -> creature.describe(privateField, "HP.")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("is not public");
        assertThatThrownBy(() -> builder.declareClass(Golem.class, golem -> golem.describe(superConstructor, "New.")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("is not a member of " + Golem.class.getName());
        assertThatThrownBy(
                        () -> builder.declareClass(Creature.class, creature -> creature.describe((Member) null, "?")))
                .isInstanceOf(NullPointerException.class);
        assertThat(builder.build().definitions().classes()).isEmpty();
    }

    @Test
    void methodsAndConstructorsListTheirParameterNamesWhenTheirClassKeepsThem() {
        var creature = engine.definitions().classes().getFirst();
        var operator = Engine.builder()
                .declareClass(IntBinaryOperator.class)
                .build()
                .definitions()
                .classes()
                .getFirst()
                .methods()
                .getFirst();

        assertThat(creature.methods().get(4).parameterNames()).containsExactly("damage", "critical");
        assertThat(creature.methods().get(4).parameterNamesPresent()).isTrue();
        assertThat(creature.constructors().getFirst()).hasToString("new(kind: string) -> Creature");
        assertThat(creature.methods().getFirst().parameterNames()).isEmpty();
        assertThat(creature.methods().getFirst().parameterNamesPresent()).isTrue();
        // The JDK is compiled without -parameters.
        assertThat(operator.parameterNames()).containsExactly("arg0", "arg1");
        assertThat(operator.parameterNamesPresent()).isFalse();
        assertThat(operator).hasToString("applyAsInt(i32, i32) -> i32");
    }

    @Test
    void hostFunctionsListTheParameterNamesOfTheirInterfaceOrThoseGiven() throws ReflectiveOperationException {
        var floorMod = MethodHandles.lookup()
                .findStatic(Math.class, "floorMod", MethodType.methodType(int.class, int.class, int.class));
        var count = MethodHandles.constant(int.class, 3);
        var functions = Engine.builder()
                .defineFunction("arc", Arc.class, (range, degrees) -> (int) (range * degrees))
                .defineFunction("mod", floorMod, "The modulus.", List.of("dividend", "divisor"))
                .defineFunction("modulus", floorMod)
                .defineFunction("count", count)
                .build()
                .definitions()
                .functions();

        assertThat(functions)
                .extracting(
                        FunctionDefinition::name,
                        FunctionDefinition::parameterNames,
                        FunctionDefinition::parameterNamesPresent)
                .containsExactly(
                        tuple("arc", List.of("range", "degrees"), true),
                        tuple("count", List.of(), true),
                        tuple("mod", List.of("dividend", "divisor"), true),
                        tuple("modulus", List.of("arg0", "arg1"), false));
        assertThat(functions)
                .extracting(FunctionDefinition::toString)
                .containsExactly(
                        "arc(range: f32, degrees: f32) -> i32",
                        "count() -> i32",
                        "mod(dividend: i32, divisor: i32) -> i32",
                        "modulus: fn(i32, i32) -> i32");
        assertThat(functions.get(2).description()).contains("The modulus.");
        // The JDK is compiled without -parameters.
        assertThat(engine.definitions().functions().getFirst().parameterNames()).containsExactly("arg0", "arg1");
    }

    @Test
    void aRedefinitionStatesItsParameterNamesAnew() throws ReflectiveOperationException {
        var floorMod = MethodHandles.lookup()
                .findStatic(Math.class, "floorMod", MethodType.methodType(int.class, int.class, int.class));
        var vm = Engine.create().newVm(_ -> {});

        vm.defineFunction("mod", floorMod, "The modulus.", List.of("dividend", "divisor"));
        var named = vm.definitions().functions().getFirst();
        vm.defineFunction("mod", floorMod, "The modulus.");

        assertThat(named.parameterNames()).containsExactly("dividend", "divisor");
        assertThat(vm.definitions().functions().getFirst().parameterNamesPresent())
                .isFalse();
        assertThat(vm.definitions().functions().getFirst().description()).contains("The modulus.");
    }

    @Test
    @SuppressWarnings("NullAway")
    void givenParameterNamesAreChecked() throws ReflectiveOperationException {
        var floorMod = MethodHandles.lookup()
                .findStatic(Math.class, "floorMod", MethodType.methodType(int.class, int.class, int.class));
        var builder = Engine.builder();
        var vm = Engine.create().newVm(_ -> {});

        assertThatThrownBy(() -> builder.defineFunction("mod", floorMod, "Mod.", List.of("dividend")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("function 'mod' has 2 parameters, but 1 parameter names are given");
        for (var invalid : List.of(" ", "", "fn", "2x", "a.b")) {
            assertThatThrownBy(() -> builder.defineFunction("mod", floorMod, "Mod.", List.of("dividend", invalid)))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("cannot name a parameter of function 'mod'");
        }
        assertThatThrownBy(() -> builder.defineFunction("mod", floorMod, "Mod.", List.of("x", "x")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("function 'mod' has two parameters named 'x'");
        assertThatThrownBy(() -> builder.defineFunction("mod", floorMod, "Mod.", Arrays.asList("x", null)))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> builder.defineFunction("mod", floorMod, "Mod.", null))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> vm.defineFunction("mod", floorMod, "Mod.", List.of("x")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(builder.build().definitions().functions()).isEmpty();
        assertThat(vm.definitions().functions()).isEmpty();
    }

    /// Returns an engine with the definitions of `engine`, described if `describe`, that gives its units to
    /// `units`.
    private static Engine described(boolean describe, Map<String, byte[]> units) {
        var builder = Engine.builder();
        builder.captureUnits(units::put);
        if (describe) {
            builder.defineFunction("dice.roll", IntUnaryOperator.class, sides -> sides, "Rolls a die.")
                    .defineConstant("rules.maxLevel", ScriptType.I32, 50, "The highest level.")
                    .declareClass(
                            Creature.class,
                            creature -> creature.description("A creature.").describe("hp", "HP."))
                    .declareStruct(Stats.class, "Stats", "Stats.")
                    .mapEnum(Element.class, "game.Element", "An element.")
                    .declareEvent("creature.died", List.of(ScriptType.of(Creature.class)), "A death.")
                    .declareHostArray("particles", ScriptType.F32, "Particles.");
        } else {
            builder.defineFunction("dice.roll", IntUnaryOperator.class, sides -> sides)
                    .defineConstant("rules.maxLevel", ScriptType.I32, 50)
                    .declareClass(Creature.class)
                    .declareStruct(Stats.class, "Stats")
                    .mapEnum(Element.class, "game.Element")
                    .declareEvent("creature.died", ScriptType.of(Creature.class))
                    .declareHostArray("particles", ScriptType.F32);
        }
        return builder.build();
    }

    /// Returns a VM of `engine` with the host variable `party.gold`, described if `describe`.
    private static Vm vm(Engine engine, boolean describe) {
        var vm = engine.newVm(_ -> {});
        if (describe) {
            vm.defineVariable("party.gold", ScriptType.I32, 10, "Gold.");
        } else {
            vm.defineVariable("party.gold", ScriptType.I32, 10);
        }
        vm.hostArray("particles").bind(1, new float[] {1.0f});
        return vm;
    }

    /// Returns the save of `vm` after it installs `module` and a creature dies.
    private static byte[] saveAfterPlaying(Vm vm, CompiledModule module) {
        vm.install(module);
        vm.raise("creature.died", new Creature("wolf"));
        return vm.save();
    }

    private static List<byte[]> classBytes(CompiledModule module) {
        return module.compilationResult().classes().stream()
                .map(GeneratedClass::classBytes)
                .toList();
    }
}
