package be.imgn.script;

import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.assertj.core.api.Assertions.tuple;

import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.layout.FieldDescription;
import be.imgn.script.internal.layout.VariantDescription;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.vm.DefinitionRecord;
import be.imgn.script.internal.vm.ModuleExport;
import be.imgn.script.internal.vm.ModuleExport.ConstantExport;
import be.imgn.script.internal.vm.ModuleExport.VariableExport;
import be.imgn.script.internal.vm.ModuleInterface;
import be.imgn.script.testsuite.fixtures.AltPosition;
import be.imgn.script.testsuite.fixtures.Position;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// The global definitions of a VM (milestone 2 design 3 and 4): the redefinition rules, names, handles, definition
/// order, snapshots and the validation of a module's dependencies at installation.
class GlobalDefinitionsTest {

    private final List<String> printed = new ArrayList<>();
    private final Engine engine = Engine.create();
    private final Vm vm = engine.newVm(printed::add);
    private final List<Boolean> interfacesSeen = new ArrayList<>();

    @Test
    void scriptsReadAndAssignAGlobalVariableThroughItsCell() {
        var gold = vm.defineVariable("gold", ScriptType.I32, 10);

        vm.load(Source.of("shop.script", "print(gold);\ngold -= 3;"));

        assertThat(printed).containsExactly("10");
        assertThat(gold.getInt()).isEqualTo(7);
        gold.setInt(40);
        vm.load(Source.of("bank.script", "print(gold);"));
        assertThat(printed).containsExactly("10", "40");
    }

    @Test
    void aCompatibleRedefinitionOfAVariableKeepsItsCellAndSetsItsValue() {
        var gold = vm.defineVariable("gold", ScriptType.I32, 10);
        vm.load(Source.of("shop.script", "fn show() { print(gold); }\nshow();"));

        var again = vm.defineVariable("gold", ScriptType.I32, 25);

        assertThat(gold.getInt()).isEqualTo(25);
        again.setInt(30);
        assertThat(gold.getInt()).isEqualTo(30);
        vm.load(Source.of("bank.script", "print(gold);"));
        assertThat(printed).containsExactly("10", "30");
    }

    @Test
    void aCompatibleRedefinitionOfAConstantChangesNothing() {
        vm.defineConstant("maxLevel", ScriptType.I32, 20);
        vm.load(Source.of("rules.script", "print(maxLevel);"));
        var before = definitions().getFirst();

        vm.defineConstant("maxLevel", ScriptType.I32, 20);

        assertThat(definitions()).containsExactly(before);
    }

    /// A host function's signature names the record class through which each struct crosses (milestone 4 design
    /// 8.2): redefining it with another record mapped to the same struct is another signature.
    @Test
    void redefiningAHostFunctionWithAnotherRecordClassIsAnotherSignature() throws ReflectiveOperationException {
        var vectorEngine = Engine.builder()
                .mapRecord(Position.class, "vec3")
                .mapRecord(AltPosition.class, "vec3")
                .build();
        var vectors = vectorEngine.newVm(printed::add);
        var lookup = MethodHandles.lookup();
        var position =
                lookup.findStatic(GlobalDefinitionsTest.class, "spawnPosition", MethodType.methodType(Position.class));
        var altPosition = lookup.findStatic(
                GlobalDefinitionsTest.class, "spawnAltPosition", MethodType.methodType(AltPosition.class));
        vectors.defineFunction("spawn", position);
        vectors.defineFunction("spawn", position);
        vectors.load(Source.of("game.script", "print(spawn());"));

        assertThatThrownBy(() -> vectors.defineFunction("spawn", altPosition))
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessage("cannot redefine 'spawn' from 'fn() -> vec3 (" + Position.class.getName() + ")' to "
                        + "'fn() -> vec3 (" + AltPosition.class.getName() + ")': module 'game' depends on it");

        var unused = vectorEngine.newVm(printed::add);
        unused.defineFunction("spawn", position);
        unused.defineFunction("spawn", altPosition);
        unused.load(Source.of("game.script", "print(spawn());"));
        assertThat(printed).containsExactly("vec3(1.0, 2.0, 3.0)", "vec3(4.0, 5.0, 6.0)");
    }

    @Test
    void anIncompatibleRedefinitionIsRejectedWhileAModuleDependsOnIt() {
        var gold = vm.defineVariable("gold", ScriptType.I32, 10);
        vm.load(Source.of("shop.script", "print(gold);"));
        vm.load(Source.of("bank.script", "fn f() { gold += 1; }"));

        assertThatThrownBy(() -> vm.defineVariable("gold", ScriptType.F32, 1.0f))
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessage("cannot redefine 'gold' from 'i32' to 'f32': modules 'shop', 'bank' depend on it");
        assertThatThrownBy(() -> vm.defineReadOnlyVariable("gold", ScriptType.I32, 1))
                .hasMessage(
                        "cannot redefine 'gold' from 'i32' to 'read-only i32': modules 'shop', 'bank' depend on it");
        assertThatThrownBy(() -> vm.defineConstant("gold", ScriptType.I32, 1))
                .hasMessage(
                        "cannot redefine 'gold' from 'i32' to 'const i32 = 1': modules 'shop', 'bank' depend on it");
        assertThat(gold.getInt()).isEqualTo(10);
        assertThat(vm.variable("gold").type()).isEqualTo(ScriptType.I32);
    }

    @Test
    void aConstantsValueIsPartOfItsSignature() {
        vm.defineConstant("title", ScriptType.STRING, "Sir");
        vm.load(Source.of("court.script", "print(title);"));

        assertThatThrownBy(() -> vm.defineConstant("title", ScriptType.STRING, "Lady"))
                .hasMessage("cannot redefine 'title' from 'const string = \"Sir\"' to 'const string = \"Lady\"': "
                        + "module 'court' depends on it");
    }

    @Test
    void floatConstantsCompareByTheirBits() {
        vm.defineConstant("zero", ScriptType.F32, -0.0f);
        vm.defineConstant("missing", ScriptType.F32, Float.NaN);
        vm.load(Source.of("physics.script", "print(zero);\nprint(missing);"));

        vm.defineConstant("missing", ScriptType.F32, Float.intBitsToFloat(0x7fc00001));
        assertThatThrownBy(() -> vm.defineConstant("zero", ScriptType.F32, 0.0f))
                .hasMessageContaining("from 'const f32 = -0.0' to 'const f32 = 0.0'");
        assertThat(printed).containsExactly("-0.0", "NaN");
    }

    @Test
    void anIncompatibleRedefinitionWithoutDependantsRetiresTheOldDefinition() {
        var gold = vm.defineVariable("gold", ScriptType.I32, 10);

        var redefined = vm.defineVariable("gold", ScriptType.F32, 2.5f);

        assertThatThrownBy(gold::getInt)
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessage("the definition of global variable 'gold' was retired by an incompatible redefinition");
        assertThatThrownBy(() -> gold.setInt(1)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(gold::get).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> gold.set(1)).isInstanceOf(IllegalStateException.class);
        assertThat(gold).hasToString("GlobalVariable[gold: i32, retired]");
        assertThat(redefined.getFloat()).isEqualTo(2.5f);
        assertThat(vm.variable("gold").getFloat()).isEqualTo(2.5f);
        vm.load(Source.of("reader.script", "print(gold);"));
        assertThat(printed).containsExactly("2.5");
    }

    @Test
    void aVariableCanBecomeAConstantAndBackWhenNoModuleDependsOnIt() {
        var gold = vm.defineVariable("gold", ScriptType.I32, 10);

        vm.defineConstant("gold", ScriptType.I32, 10);

        assertThatThrownBy(gold::getInt).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> vm.variable("gold")).hasMessage("'gold' is not a global variable: it is a constant");
        assertThat(vm.defineVariable("gold", ScriptType.I32, 3).getInt()).isEqualTo(3);
    }

    @Test
    void aModuleWhoseInitialiserTrappedDoesNotDependOnAnything() {
        vm.defineVariable("gold", ScriptType.I32, 0);
        assertThatThrownBy(() -> vm.load(Source.of("broken.script", "print(gold);\nprint(1 / gold);")))
                .isInstanceOf(ScriptTrap.class);

        vm.defineVariable("gold", ScriptType.F32, 1.0f);

        assertThat(vm.variable("gold").getFloat()).isEqualTo(1.0f);
    }

    @Test
    void definitionOrderKeepsCompatibleRedefinitionsInPlaceAndMovesIncompatibleOnesToTheEnd() {
        vm.defineVariable("a", ScriptType.I32, 1);
        vm.defineConstant("b", ScriptType.BOOL, true);
        vm.defineVariable("c", ScriptType.STRING, "c");

        vm.defineVariable("a", ScriptType.I32, 2);
        vm.defineConstant("b", ScriptType.BOOL, false);

        assertThat(definitions()).extracting(DefinitionRecord::path).containsExactly("a", "c", "b");
    }

    @Test
    void aPathCannotBeBothADefinitionAndANamespace() {
        vm.defineVariable("character.current.level", ScriptType.I32, 1);
        vm.defineConstant("rules", ScriptType.I32, 1);

        assertThatThrownBy(() -> vm.defineVariable("character", ScriptType.I32, 1))
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessageContaining("'character'")
                .hasMessageContaining("namespace");
        assertThatThrownBy(() -> vm.defineConstant("character.current", ScriptType.I32, 1))
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessageContaining("namespace");
        assertThatThrownBy(() -> vm.defineVariable("rules.max", ScriptType.I32, 1))
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessageContaining("'rules'");
        assertThatThrownBy(() -> vm.defineVariable("character.current.level.max", ScriptType.I32, 1))
                .isExactlyInstanceOf(IllegalStateException.class);
        vm.defineVariable("character.current.name", ScriptType.STRING, "Aria");
        assertThat(definitions())
                .extracting(DefinitionRecord::path)
                .containsExactly("character.current.level", "rules", "character.current.name");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "1gold",
                "gold.",
                ".gold",
                "a..b",
                "a b",
                "a-b",
                "_",
                "a._",
                "if",
                "a.while",
                "math",
                "math.tau",
                "i32.big",
                "random",
                "print.x",
                "gold$"
            })
    void invalidPathsAreRejected(String path) {
        assertThatThrownBy(() -> vm.defineVariable(path, ScriptType.I32, 1))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("'" + path + "' is not a valid global name: ");
        assertThatThrownBy(() -> vm.defineConstant(path, ScriptType.I32, 1))
                .isExactlyInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> vm.variable(path)).isExactlyInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void validPathsMayUseUnderscoresAndDigits() {
        vm.defineVariable("_hidden", ScriptType.I32, 1);
        vm.defineVariable("quest2.flag_3", ScriptType.BOOL, true);
        vm.defineVariable("characters.math", ScriptType.I32, 1);

        assertThat(definitions()).hasSize(3);
    }

    @Test
    void definitionArgumentsAreChecked() {
        assertThatThrownBy(() -> vm.defineVariable("gold", ScriptType.VOID, 1))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("'gold' cannot be of type 'void', which has no value");
        assertThatThrownBy(() -> vm.defineVariable("gold", ScriptType.I32, 1.0f))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Integer");
        assertThatThrownBy(() -> vm.defineReadOnlyVariable("gold", ScriptType.F32, 1.0))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Float");
        assertThatThrownBy(() -> vm.defineConstant("gold", ScriptType.BOOL, "true"))
                .isExactlyInstanceOf(IllegalArgumentException.class);
        assertThat(definitions()).isEmpty();
    }

    @SuppressWarnings("NullAway")
    @Test
    void nullArgumentsAreRejected() {
        assertThatThrownBy(() -> vm.defineVariable(null, ScriptType.I32, 1)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> vm.defineReadOnlyVariable("gold", null, 1)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> vm.defineVariable("gold", ScriptType.I32, null))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> vm.defineConstant("gold", ScriptType.I32, null))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> vm.variable(null)).isInstanceOf(NullPointerException.class);
        var gold = vm.defineVariable("gold", ScriptType.STRING, "x");
        assertThatThrownBy(() -> gold.set(null)).isInstanceOf(NullPointerException.class);
        assertThat(definitions()).hasSize(1);
    }

    @Test
    void aStringConstantMustFitInAClassFileConstant() {
        vm.defineConstant("fits", ScriptType.STRING, "x".repeat(65_535));

        assertThatThrownBy(() -> vm.defineConstant("long", ScriptType.STRING, "ࠀ".repeat(21_846)))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("the value of constant 'long' is too long: 65538 bytes, the limit is 65535");
    }

    @Test
    void typedAccessorsCheckTheType() {
        var count = vm.defineVariable("count", ScriptType.I32, 1);
        var ratio = vm.defineVariable("ratio", ScriptType.F32, 0.5f);
        var ready = vm.defineReadOnlyVariable("ready", ScriptType.BOOL, false);
        var title = vm.defineVariable("title", ScriptType.STRING, "Sir");

        ratio.setFloat(0.25f);
        ready.setBoolean(true);
        title.set("Lady");

        assertThat(count.getInt()).isEqualTo(1);
        assertThat(ratio.getFloat()).isEqualTo(0.25f);
        assertThat(ready.getBoolean()).isTrue();
        assertThat(title.get()).isEqualTo("Lady");
        assertThat(count.get()).isEqualTo(1);
        assertThatThrownBy(count::getFloat)
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessage("'count' is of type 'i32', not 'f32'");
        assertThatThrownBy(() -> ratio.setInt(1)).isExactlyInstanceOf(IllegalStateException.class);
        assertThatThrownBy(title::getBoolean).isExactlyInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> title.set(1)).isExactlyInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void handlesDescribeTheirVariable() {
        var level = vm.defineReadOnlyVariable("character.current.level", ScriptType.I32, 3);

        assertThat(level.name()).isEqualTo("character.current.level");
        assertThat(level.type()).isEqualTo(ScriptType.I32);
        assertThat(level.isReadOnly()).isTrue();
        assertThat(vm.variable("character.current.level").isReadOnly()).isTrue();
        assertThat(level).hasToString("GlobalVariable[character.current.level: read-only i32]");
    }

    @Test
    void theHostSetsAReadOnlyVariableThatScriptsRead() {
        var level = vm.defineReadOnlyVariable("level", ScriptType.I32, 3);
        vm.load(Source.of("hud.script", "fn show() { print(level); }"));

        level.setInt(4);
        vm.load(Source.of("frame.script", "print(level);"));

        assertThat(printed).containsExactly("4");
    }

    @Test
    void variableRejectsNamespacesConstantsAndUnknownPaths() {
        vm.defineVariable("character.current.level", ScriptType.I32, 3);
        vm.defineConstant("maxLevel", ScriptType.I32, 20);

        assertThatThrownBy(() -> vm.variable("character.current"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("'character.current' is not a global variable: it is a namespace");
        assertThatThrownBy(() -> vm.variable("maxLevel"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("'maxLevel' is not a global variable: it is a constant");
        assertThatThrownBy(() -> vm.variable("character.current.gold"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("'character.current.gold' is not a global variable: it is not defined");
        assertThatThrownBy(() -> vm.variable("character.current.level.max"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("'character.current.level.max' is not a global variable: it is not defined");
    }

    @Test
    void aSnapshotDoesNotSeeLaterDefinitions() {
        vm.defineVariable("gold", ScriptType.I32, 1);
        var snapshot = vm.definitions();

        vm.defineVariable("silver", ScriptType.I32, 2);
        vm.defineVariable("gold", ScriptType.F32, 1.0f);

        var exception = catchThrowableOfType(
                CompilationException.class,
                () -> engine.compile(Source.of("purse.script", "print(silver);"), snapshot));
        assertThat(exception.diagnostics()).extracting(Diagnostic::message).containsExactly("unknown name 'silver'");
        engine.compile(Source.of("purse.script", "let g: i32 = gold;"), snapshot);
    }

    @Test
    void aModuleCompiledAgainstASnapshotInstallsAfterUnrelatedDefinitions() {
        vm.defineVariable("gold", ScriptType.I32, 5);
        vm.defineConstant("bonus", ScriptType.I32, 2);
        var module = engine.compile(Source.of("purse.script", "print(gold + bonus);"), vm.definitions());

        vm.defineVariable("silver", ScriptType.I32, 2);
        vm.defineVariable("gold", ScriptType.I32, 7);
        vm.install(module);

        assertThat(printed).containsExactly("9");
    }

    @Test
    void installationRejectsAModuleWhoseDependencyChangedNamingTheFirstChangedOne() {
        vm.defineVariable("gold", ScriptType.I32, 5);
        vm.defineConstant("bonus", ScriptType.I32, 2);
        vm.defineVariable("title", ScriptType.STRING, "Sir");
        var module = engine.compile(
                Source.of("purse.script", "print(title);\nprint(bonus);\nprint(gold);"), vm.definitions());

        vm.defineVariable("gold", ScriptType.F32, 5.0f);
        vm.defineConstant("bonus", ScriptType.I32, 3);

        var exception = catchThrowableOfType(DefinitionsChangedException.class, () -> vm.install(module));
        assertThat(exception.definitionName()).isEqualTo("bonus");
        assertThat(exception)
                .hasMessage("global 'bonus' changed from 'const i32 = 2' to 'const i32 = 3' since the module was "
                        + "compiled");
        assertThat(printed).isEmpty();
        vm.defineConstant("bonus", ScriptType.I32, 2);
        var second = catchThrowableOfType(DefinitionsChangedException.class, () -> vm.install(module));
        assertThat(second).hasMessage("global 'gold' changed from 'i32' to 'f32' since the module was compiled");
        vm.defineVariable("gold", ScriptType.I32, 1);
        vm.install(module);
        assertThat(printed).containsExactly("Sir", "2", "1");
    }

    @Test
    void installationRejectsAModuleWhoseDependencyIsNotDefinedInTheVm() {
        var other = engine.newVm(printed::add);
        other.defineReadOnlyVariable("level", ScriptType.I32, 5);
        var module = engine.compile(Source.of("hud.script", "print(level);"), other.definitions());

        var exception = catchThrowableOfType(DefinitionsChangedException.class, () -> vm.install(module));

        assertThat(exception.definitionName()).isEqualTo("level");
        assertThat(exception)
                .hasMessage("global 'level' ('read-only i32' when the module was compiled) is not defined");
        other.install(module);
        assertThat(printed).containsExactly("5");
    }

    @Test
    void aRejectedInstallationRegistersNoDependant() {
        vm.defineVariable("gold", ScriptType.I32, 5);
        vm.defineVariable("bonus", ScriptType.I32, 1);
        var module = engine.compile(Source.of("purse.script", "print(gold);\nprint(bonus);"), vm.definitions());
        vm.defineVariable("bonus", ScriptType.F32, 1.0f);

        assertThatThrownBy(() -> vm.install(module)).isInstanceOf(DefinitionsChangedException.class);

        vm.defineVariable("gold", ScriptType.F32, 1.0f);
        assertThat(vm.variable("gold").type()).isEqualTo(ScriptType.F32);
    }

    // The host functions below are package-private, not private, because only their method handles use them.

    /// Returns the position `(1, 2, 3)`.
    static Position spawnPosition() {
        return new Position(1, 2, 3);
    }

    /// Returns the position `(4, 5, 6)`.
    static AltPosition spawnAltPosition() {
        return new AltPosition(4, 5, 6);
    }

    @Test
    void anInstalledModulesInterfaceIsInTheSnapshotWithItsSignaturesLayoutsAndConstantValues() {
        vm.load(Source.of("combat.script", """
                export struct Hit { damage: i32, at: vec3 }
                export enum Outcome { Struck(Hit), Missed }
                export struct Rules { pick: fn(Hit) -> Outcome, rounds: i32 }
                export const limit = 3;
                export const label = "combat";
                export const origin = Hit { damage: 0, at: vec3(0.0, 0.0, 0.0) };
                export const apply = applyHit;
                export const rules = Rules { pick: applyHit, rounds: 2 };
                export let name = "c";
                export var lastHit: Option<Hit> = None;
                export fn applyHit(h: Hit) -> Outcome { return Outcome.Struck(h); }
                fn hidden() { }
                var secret = 1;
                """));

        var combat = requireNonNull(vm.definitions().scope().moduleInterface("combat"));

        assertThat(combat.moduleName()).isEqualTo("combat");
        assertThat(combat.exports())
                .extracting(ModuleExport::name)
                .containsExactly(
                        "Hit",
                        "Outcome",
                        "Rules",
                        "limit",
                        "label",
                        "origin",
                        "apply",
                        "rules",
                        "name",
                        "lastHit",
                        "applyHit");
        var function = (ModuleExport.FunctionExport) requireNonNull(combat.export("applyHit"));
        assertThat(function.function().parameterTypes())
                .extracting(Type::displayName)
                .containsExactly("Hit");
        assertThat(function.function().returnType().displayName()).isEqualTo("Outcome");
        var hit = (ModuleExport.TypeExport) requireNonNull(combat.export("Hit"));
        assertThat(hit.type().type().displayName()).isEqualTo("Hit");
        assertThat(hit.layout().fields())
                .extracting(FieldDescription::name, FieldDescription::slots)
                .containsExactly(tuple("damage", List.of(0)), tuple("at", List.of(1, 2, 3)));
        var outcome = (ModuleExport.TypeExport) requireNonNull(combat.export("Outcome"));
        assertThat(outcome.layout().variants())
                .extracting(VariantDescription::name, VariantDescription::tag)
                .containsExactly(tuple("Struck", 0), tuple("Missed", 1));
        assertThat(combat.exports())
                .filteredOn(ModuleExport.ConstantExport.class::isInstance)
                .map(ModuleExport.ConstantExport.class::cast)
                .extracting(export -> export.type().displayName(), ModuleExport.ConstantExport::value)
                .containsExactly(
                        tuple("i32", 3),
                        tuple("string", "combat"),
                        tuple("Hit", ((ConstantExport) requireNonNull(combat.export("origin"))).value()),
                        tuple("fn(Hit) -> Outcome", ((ConstantExport) requireNonNull(combat.export("apply"))).value()),
                        tuple("Rules", ((ConstantExport) requireNonNull(combat.export("rules"))).value()));
        assertThat(((ConstantExport) requireNonNull(combat.export("origin"))).value())
                .isInstanceOf(BoundExpression.CompoundConstant.class);
        // A value that holds a function names the exporting module's function, which importers link from its
        // installation (plan amendment 63).
        assertThat(((ConstantExport) requireNonNull(combat.export("apply"))).value())
                .isInstanceOfSatisfying(
                        BoundExpression.FunctionConstant.class,
                        constant -> assertThat(constant.function())
                                .isSameAs(((ModuleExport.FunctionExport) requireNonNull(combat.export("applyHit")))
                                        .function()));
        assertThat(((ConstantExport) requireNonNull(combat.export("rules"))).value())
                .isInstanceOf(BoundExpression.CompoundConstant.class);
        assertThat(combat.export("name")).isEqualTo(new VariableExport("name", BuiltinType.STRING, false));
        var lastHit = (VariableExport) requireNonNull(combat.export("lastHit"));
        assertThat(lastHit.type().displayName()).isEqualTo("Option<Hit>");
        assertThat(lastHit.mutable()).isTrue();
        assertThat(combat.export("hidden")).isNull();
        assertThat(combat.export("secret")).isNull();
    }

    @Test
    void everyInstalledModuleHasAnInterfaceInInstallationOrder() {
        vm.load(Source.of("first.script", "print(1);"));
        vm.load(Source.of("second.script", "export fn f() { }"));

        var interfaces = vm.definitions().scope().moduleInterfaces();

        assertThat(interfaces).extracting(ModuleInterface::moduleName).containsExactly("first", "second");
        assertThat(interfaces.getFirst().exports()).isEmpty();
    }

    @Test
    void aSnapshotKeepsTheInterfacesOfTheModulesInstalledWhenItWasTaken() {
        var before = vm.definitions();

        vm.load(Source.of("combat.script", "export fn f() { }"));

        assertThat(before.scope().moduleInterface("combat")).isNull();
        assertThat(before.scope().moduleInterfaces()).isEmpty();
        assertThat(vm.definitions().scope().moduleInterface("combat")).isNotNull();
    }

    @Test
    void aFailedInstallationLeavesNoInterface() {
        vm.defineVariable("gold", ScriptType.I32, 0);
        assertThatThrownBy(() -> vm.load(Source.of("broken.script", "export var ratio = 1 / gold;")))
                .isInstanceOf(ScriptTrap.class);

        assertThat(vm.definitions().scope().moduleInterface("broken")).isNull();
        assertThat(vm.definitions().scope().moduleInterfaces()).isEmpty();
        vm.load(Source.of("broken.script", "export var ratio = 1;"));
        assertThat(vm.definitions().scope().moduleInterface("broken")).isNotNull();
    }

    @Test
    void aModuleHasNoInterfaceWhileItsInitialiserRuns() throws ReflectiveOperationException {
        var probe = MethodHandles.lookup()
                .findVirtual(GlobalDefinitionsTest.class, "recordCombatInterface", MethodType.methodType(void.class))
                .bindTo(this);
        vm.defineFunction("probe", probe);

        vm.load(Source.of("combat.script", "export fn f() { }\nprobe();"));

        assertThat(interfacesSeen).containsExactly(false);
        assertThat(vm.definitions().scope().moduleInterface("combat")).isNotNull();
    }

    /// The host function `probe`: records whether the definitions hold the interface of `combat`.
    void recordCombatInterface() {
        interfacesSeen.add(vm.definitions().scope().moduleInterface("combat") != null);
    }

    private List<DefinitionRecord> definitions() {
        return ApiAccess.factory().runtimeOf(vm).globals().scope().definitions();
    }
}
