package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import be.imgn.script.HostValuesFixtures.Die;
import be.imgn.script.HostValuesFixtures.Element;
import be.imgn.script.HostValuesFixtures.MonsterDef;
import be.imgn.script.HostValuesFixtures.NameCheck;
import be.imgn.script.HostValuesFixtures.Stats;
import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntUnaryOperator;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/// Script content as the host finds and validates it (design 5.19): the exports of a module with their types and
/// locations, errors the host reports at a declaration, and host functions failing as diagnostics of the script.
class HostContentTest {

    private static final Source SKELETON = Source.of("monsters/skeleton.script", """
            export enum Element { FIRE, ICE }
            export struct Loot { gold: i32 }
            export const BONE_KNIGHT: MonsterDef = MonsterDef {
                name: "bone knight", health: 40, id: 1i64, stats: Stats { attack: 5, speed: 1.0 } };
            export const WEAK: MonsterDef =
                MonsterDef { name: "weakling", health: 0, id: 2i64, stats: Stats { attack: 1, speed: 0.5 } };
            export var pack: List<MonsterDef> = [BONE_KNIGHT];
            export let best: Option<MonsterDef> = None;
            export let drops: Map<string, Loot> = [:];
            export let named: Map<string, MonsterDef> = [:];
            export fn summon(name: string) -> i32 { return check(name); }
            const HIDDEN = 1;
            """);

    private final List<String> printed = new ArrayList<>();

    /// An engine whose host function `check` fails for an unknown monster name, and for an empty one.
    private static Engine checkingEngine() {
        return Engine.builder()
                .declareStruct(Stats.class)
                .declareStruct(MonsterDef.class)
                .mapEnum(Element.class, "monsters.skeleton.Element")
                .defineFunction("check", NameCheck.class, name -> {
                    if (name.equals("skeletn")) {
                        throw new HostFunctionException("no monster named 'skeletn'");
                    }
                    if (name.isEmpty()) {
                        throw new IllegalStateException("a name is needed");
                    }
                    return name.length();
                })
                .build();
    }

    @Test
    void theExportsOfAModuleAreListedInSourceOrderWithTheirKindsTypesAndLocations() {
        var vm = checkingEngine().newVm(printed::add);
        vm.load(SKELETON);

        var exports = vm.exports("monsters.skeleton");

        assertThat(exports)
                .extracting(Export::name)
                .containsExactly("Element", "Loot", "BONE_KNIGHT", "WEAK", "pack", "best", "drops", "named", "summon");
        assertThat(exports)
                .extracting(Export::kind)
                .containsExactly(
                        Inspection.Kind.ENUM,
                        Inspection.Kind.STRUCT,
                        Inspection.Kind.CONSTANT,
                        Inspection.Kind.CONSTANT,
                        Inspection.Kind.VARIABLE,
                        Inspection.Kind.READ_ONLY_VARIABLE,
                        Inspection.Kind.READ_ONLY_VARIABLE,
                        Inspection.Kind.READ_ONLY_VARIABLE,
                        Inspection.Kind.FUNCTION);
        assertThat(exports)
                .extracting(export -> export.type().name())
                .containsExactly(
                        "Element",
                        "Loot",
                        "MonsterDef",
                        "MonsterDef",
                        "List<MonsterDef>",
                        "Option<MonsterDef>",
                        "Map<string, Loot>",
                        "Map<string, MonsterDef>",
                        "fn(string) -> i32");
        assertThat(exports).extracting(export -> export.location().line()).containsExactly(1, 2, 3, 5, 7, 8, 9, 10, 11);
        assertThat(exports)
                .extracting(export -> export.location().sourceName())
                .containsOnly("monsters/skeleton.script");
        var monsterDef = new TypeInfo.Struct("MonsterDef", List.of(MonsterDef.class));
        assertThat(exports.get(2).type()).isEqualTo(monsterDef);
        assertThat(exports.get(0).type())
                .isEqualTo(new TypeInfo.EnumType("Element", "monsters.skeleton", List.of("FIRE", "ICE"), false));
        assertThat(exports.get(1).type()).isEqualTo(new TypeInfo.Struct("Loot", List.of()));
        assertThat(exports.get(4).type()).isEqualTo(new TypeInfo.ListOf(monsterDef));
        assertThat(exports.get(5).type()).isEqualTo(new TypeInfo.OptionOf(monsterDef));
        assertThat(exports.get(8).type())
                .isEqualTo(new TypeInfo.FunctionOf(List.of(TypeInfo.Builtin.STRING), TypeInfo.Builtin.I32));
        assertThatThrownBy(() -> exports.add(exports.getFirst())).isInstanceOf(UnsupportedOperationException.class);
    }

    /// The built-in types are the constants of [TypeInfo.Builtin], which no other name makes.
    @Test
    void theBuiltInTypesAreConstants() {
        assertThat(List.of(
                        TypeInfo.Builtin.I32,
                        TypeInfo.Builtin.I64,
                        TypeInfo.Builtin.F32,
                        TypeInfo.Builtin.BOOL,
                        TypeInfo.Builtin.STRING,
                        TypeInfo.Builtin.UNIT))
                .extracting(TypeInfo::name)
                .containsExactly("i32", "i64", "f32", "bool", "string", "()");
        assertThat(new TypeInfo.Builtin("i64")).isEqualTo(TypeInfo.Builtin.I64);
        assertThat(new TypeInfo.FunctionOf(List.of(TypeInfo.Builtin.I32), TypeInfo.Builtin.UNIT).name())
                .isEqualTo("fn(i32)");
        assertThatThrownBy(() -> new TypeInfo.Builtin("f64"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("'f64' is no built-in type");
    }

    @Test
    void everyExportedValueOfAStructIsFoundAndRead() {
        var vm = checkingEngine().newVm(printed::add);
        vm.load(SKELETON);

        var definitions = new ArrayList<MonsterDef>();
        for (var export : vm.exports("monsters.skeleton")) {
            if (export.kind() != Inspection.Kind.FUNCTION
                    && export.type() instanceof TypeInfo.Struct struct
                    && struct.records().contains(MonsterDef.class)) {
                definitions.add(vm.value("monsters.skeleton", export.name(), MonsterDef.class));
            }
        }

        assertThat(definitions).extracting(MonsterDef::name).containsExactly("bone knight", "weakling");
    }

    @Test
    void aCompiledModuleListsTheSameExportsBeforeItsInstallation() {
        var engine = checkingEngine();
        var vm = engine.newVm(printed::add);

        var module = engine.compile(SKELETON, vm.definitions());
        var before = module.exports();
        vm.install(module);

        assertThat(before).isEqualTo(vm.exports("monsters.skeleton"));
    }

    @Test
    void aModuleWithoutExportsListsNone() {
        var vm = checkingEngine().newVm(printed::add);
        vm.load(Source.of("empty.script", "const A = 1;\nprint(A);"));

        assertThat(vm.exports("empty")).isEmpty();
    }

    @SuppressWarnings("NullAway")
    @Test
    void exportsOfAnUnknownModuleAreRefused() {
        var vm = checkingEngine().newVm(printed::add);

        assertThatThrownBy(() -> vm.exports("monsters"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("no module named 'monsters' is installed");
        assertThatThrownBy(() -> vm.exports(null)).isExactlyInstanceOf(NullPointerException.class);
    }

    @Test
    void aValidationErrorIsReportedAtTheDeclaration() {
        var vm = checkingEngine().newVm(printed::add);
        vm.load(SKELETON);

        var weak = vm.exports("monsters.skeleton").stream()
                .filter(export -> export.name().equals("WEAK"))
                .findFirst()
                .orElseThrow();
        var error = Diagnostic.error(weak.location(), "MONSTER01", "a monster needs some health", SKELETON);

        assertThat(error.severity()).isEqualTo(Diagnostic.Severity.ERROR);
        assertThat(error.code()).isEqualTo("MONSTER01");
        assertThat(error.toString())
                .isEqualTo("monsters/skeleton.script:5:14: error MONSTER01: a monster needs some health");
        assertThat(error.render()).isEqualTo("""
                        error[MONSTER01]: a monster needs some health
                         --> monsters/skeleton.script:5:14
                          |
                        5 | export const WEAK: MonsterDef =
                          |              ^^^^
                        """);
    }

    @SuppressWarnings("NullAway")
    @Test
    void aHostErrorIsRefusedWithoutACodeOrAMessageOrInAnotherSource() {
        var location = new SourceLocation("monsters/skeleton.script", 1, 1, 0, 6);
        var other = Source.of("other.script", "let a = 1;");

        assertThatThrownBy(() -> Diagnostic.error(location, " ", "message", SKELETON))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("a diagnostic needs a code and a message");
        assertThatThrownBy(() -> Diagnostic.error(location, "CODE", "", SKELETON))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("a diagnostic needs a code and a message");
        assertThatThrownBy(() -> Diagnostic.error(location, "CODE", "message", other))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("the location is in 'monsters/skeleton.script', not in the source 'other.script'");
        assertThatThrownBy(() -> Diagnostic.error(null, "CODE", "message", SKELETON))
                .isExactlyInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> Diagnostic.error(location, "CODE", "message", null))
                .isExactlyInstanceOf(NullPointerException.class);
    }

    @Test
    void aHostErrorPastTheEndOfTheSourceShowsAnEmptyLine() {
        var location = new SourceLocation("monsters/skeleton.script", 40, 1, 0, 0);

        var error = Diagnostic.error(location, "MONSTER02", "missing boss", SKELETON);

        assertThat(error.sourceLine()).isEmpty();
        assertThat(error.render()).startsWith("error[MONSTER02]: missing boss\n");
    }

    @Test
    void aHostFunctionExceptionReadsAsADiagnosticAtTheCallingLine() {
        var vm = checkingEngine().newVm(printed::add);
        vm.load(SKELETON);

        var trap = catchThrowableOfType(ScriptTrap.class, () -> vm.call("monsters.skeleton", "summon", "skeletn"));

        assertThat(trap.kind()).isEqualTo(TrapKind.JAVA_EXCEPTION);
        assertThat(trap).hasMessage("no monster named 'skeletn'").hasCauseInstanceOf(HostFunctionException.class);
        assertThat(trap.location()).contains(new SourceLocation("monsters/skeleton.script", 11, 48, 572, 583));
        assertThat(trap.render()).isEqualTo("""
                        monsters/skeleton.script:11:48: no monster named 'skeletn'
                            at summon (monsters/skeleton.script:11:48)
                        """);
    }

    @Test
    void anyOtherExceptionNamesItselfInTheTrapMessage() {
        var vm = checkingEngine().newVm(printed::add);
        vm.load(SKELETON);

        var trap = catchThrowableOfType(ScriptTrap.class, () -> vm.call("monsters.skeleton", "summon", ""));

        assertThat(trap.kind()).isEqualTo(TrapKind.JAVA_EXCEPTION);
        assertThat(trap).hasMessage("java exception: java.lang.IllegalStateException: a name is needed");
        assertThat(trap.render())
                .startsWith(
                        "monsters/skeleton.script:11:48: java exception: java.lang.IllegalStateException: a name is "
                                + "needed\n");
    }

    @Test
    void theNamedExceptionTypesAndTheirSubclassesGiveTrapsTheirMessageAlone() {
        var engine = Engine.builder()
                .declareClass(Die.class)
                .defineFunction("check", NameCheck.class, name -> {
                    throw new IllegalArgumentException("no monster named '" + name + "'");
                })
                .plainTrapMessages(IllegalArgumentException.class)
                .build();
        var vm = engine.newVm(printed::add);

        var named = catchThrowableOfType(ScriptTrap.class, () -> vm.evaluate("new Die().roll(0)"));
        var subclass = catchThrowableOfType(ScriptTrap.class, () -> vm.evaluate("new Die().roll(1)"));
        var hostFunction = catchThrowableOfType(ScriptTrap.class, () -> vm.evaluate("check(\"skeletn\")"));
        var notNamed = catchThrowableOfType(ScriptTrap.class, () -> vm.evaluate("new Die().roll(2)"));
        var withoutMessage = catchThrowableOfType(ScriptTrap.class, () -> vm.evaluate("new Die().roll(-1)"));
        vm.load(Source.of("dice.script", "export fn roll(sides: i32) -> i32 { return new Die().roll(sides); }"));
        var throughFunction = catchThrowableOfType(
                ScriptTrap.class,
                () -> vm.function("dice", "roll", IntUnaryOperator.class).applyAsInt(0));

        assertThat(engine.plainTrapMessages()).containsExactly(IllegalArgumentException.class);
        assertThat(named)
                .hasMessage("bound must be positive: 0")
                .hasCauseExactlyInstanceOf(IllegalArgumentException.class);
        assertThat(named.kind()).isEqualTo(TrapKind.JAVA_EXCEPTION);
        assertThat(named.render()).startsWith("<snippet>:1:11: bound must be positive: 0\n");
        assertThat(subclass).hasMessage("one side makes no die").hasCauseExactlyInstanceOf(NumberFormatException.class);
        assertThat(hostFunction).hasMessage("no monster named 'skeletn'");
        assertThat(hostFunction.kind()).isEqualTo(TrapKind.JAVA_EXCEPTION);
        assertThat(notNamed).hasMessage("java exception: java.lang.IllegalStateException: a coin is no die");
        assertThat(withoutMessage).hasMessage("java exception: java.lang.IllegalArgumentException");
        assertThat(throughFunction.render()).startsWith("dice.script:1:54: bound must be positive: 0\n");
        assertThat(Engine.create().plainTrapMessages()).isEmpty();
    }

    @SuppressWarnings({"NullAway", "unchecked", "rawtypes"})
    @Test
    void plainTrapMessagesRefusesScriptTrapAndItsSupertypes() {
        var builder = Engine.builder();

        for (var type : List.<Class>of(ScriptTrap.class, RuntimeException.class, Exception.class, Throwable.class)) {
            assertThatThrownBy(() -> builder.plainTrapMessages((Class<? extends RuntimeException>) type))
                    .isExactlyInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining(type.getName());
        }
        assertThatThrownBy(() -> builder.plainTrapMessages(IllegalStateException.class, null))
                .isExactlyInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> builder.plainTrapMessages((Class<? extends RuntimeException>[]) null))
                .isExactlyInstanceOf(NullPointerException.class);
        assertThat(builder.plainTrapMessages(IllegalStateException.class, HostFunctionException.class)
                        .plainTrapMessages(IllegalStateException.class)
                        .build()
                        .plainTrapMessages())
                .containsExactly(IllegalStateException.class, HostFunctionException.class);
    }

    @Test
    void aHostFunctionExceptionWithABlankMessageNamesItself() {
        var trap = new ScriptTrap(TrapKind.JAVA_EXCEPTION, new HostFunctionException(" "));

        assertThat(trap).hasMessage("java exception: be.imgn.script.HostFunctionException:  ");
    }

    @Test
    void aTrapInAnInitialiserRendersEveryScriptFrame() {
        var vm = checkingEngine().newVm(printed::add);

        var trap = catchThrowableOfType(
                ScriptTrap.class,
                () -> vm.load(Source.of(
                        "monsters/skeleton.script",
                        "fn summon(name: string) -> i32 {\n    return check(name);\n}\n"
                                + "let a = summon(\"skeletn\");")));

        assertThat(trap.location()).map(SourceLocation::line).contains(2);
        assertThat(trap.render())
                .startsWith("monsters/skeleton.script:2:12: no monster named 'skeletn'\n    at summon ");
        assertThat(trap.render().lines()).hasSize(1 + trap.scriptStackTrace().size());
    }

    @Test
    void aTrapWithoutAScriptFrameHasNoLocation() {
        var trap = new ScriptTrap(TrapKind.JAVA_EXCEPTION, new HostFunctionException("outside"));

        assertThat(trap.scriptStackTrace()).isEmpty();
        assertThat(trap.location()).isEmpty();
        assertThat(trap.render()).isEqualTo("outside\n");
    }

    @SuppressWarnings("NullAway")
    @Test
    void aHostFunctionExceptionNeedsAMessage() {
        var cause = new IllegalStateException("inner");

        assertThat(new HostFunctionException("bad", cause)).hasMessage("bad").hasCause(cause);
        assertThatThrownBy(() -> new HostFunctionException(null)).isExactlyInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new HostFunctionException("bad", null))
                .isExactlyInstanceOf(NullPointerException.class);
    }

    @SuppressWarnings("NullAway")
    @Test
    void mapEnumChecksItsArguments() throws ReflectiveOperationException {
        var builder = Engine.builder().mapEnum(Element.class, "monsters.Element");

        assertThatThrownBy(() -> builder.mapEnum(Element.class, "Element"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("'Element' does not name a script enum: it must be a module's name, a '.' and the enum's "
                        + "name, such as 'monsters.Element'");
        assertThatThrownBy(() -> builder.mapEnum(Element.class, "monsters.fn"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("'monsters.fn' does not name a script enum");
        assertThatThrownBy(() -> builder.mapEnum(Element.class, "monsters.undead.Element"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("cannot map " + Element.class.getName() + " to 'monsters.undead.Element': it is mapped to "
                        + "'monsters.Element'");
        assertThatThrownBy(() -> builder.mapEnum(HostValuesFixtures.Weather.class, "monsters.Element"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("cannot map " + HostValuesFixtures.Weather.class.getName() + " to 'monsters.Element': "
                        + Element.class.getName() + " is mapped to it");
        // Only a raw call reaches the check of the class, which the parameter's type otherwise makes.
        var mapEnum = Engine.Builder.class.getMethod("mapEnum", Class.class, String.class);
        assertThatThrownBy(() -> mapEnum.invoke(builder, Supplier.class, "monsters.Element"))
                .isExactlyInstanceOf(InvocationTargetException.class)
                .cause()
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("java.util.function.Supplier is not an enum class");
        assertThatThrownBy(() -> builder.mapEnum(null, "monsters.Element"))
                .isExactlyInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> builder.mapEnum(Element.class, null)).isExactlyInstanceOf(NullPointerException.class);
        assertThat(builder.mapEnum(Element.class, "monsters.Element")).isSameAs(builder);
    }
}
