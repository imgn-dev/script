package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.ArenaFixtures.Hero;
import be.imgn.script.RecordMappingTest.Position;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;
import java.util.function.IntUnaryOperator;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.EnumSource;

/// Snippets through the public API (milestone 2 design 6, 13): handles of each result type, `evaluate`, relinking
/// after redefinitions, and compiled snippets installed into VMs.
@ParameterizedClass
@EnumSource(Metering.class)
class SnippetsTest {

    private final Metering metering;

    private final List<String> printed = new ArrayList<>();
    private final Engine engine;
    private final Vm vm;

    SnippetsTest(Metering metering) {
        this.metering = metering;
        engine = metering.builder().build();
        vm = engine.newVm(printed::add);
    }

    @Test
    void handlesOfEachResultTypeReturnTheSnippetsResultUnboxed() {
        vm.defineVariable("gold", ScriptType.I32, 10);

        assertThat(vm.snippet("gold * 2", IntSupplier.class).getAsInt()).isEqualTo(20);
        assertThat(vm.snippet("1.5 * 3.0", FloatSnippet.class).get()).isEqualTo(4.5f);
        assertThat(vm.snippet("gold >= 10", BooleanSupplier.class).getAsBoolean())
                .isTrue();
        assertThat(vm.snippet("\"gold: ${gold}\"", StringSnippet.class).get()).isEqualTo("gold: 10");
        vm.snippet("gold += 5; print(gold);", Runnable.class).run();
        assertThat(printed).containsExactly("15");
    }

    @Test
    void aHandleEvaluatesTheSnippetOnEachCall() {
        var gold = vm.defineVariable("gold", ScriptType.I32, 1);
        var doubled = vm.snippet("gold * 2", IntSupplier.class);

        assertThat(doubled.getAsInt()).isEqualTo(2);
        gold.setInt(21);
        assertThat(doubled.getAsInt()).isEqualTo(42);
    }

    @Test
    void evaluateReturnsTheBoxedValueOfTheTrailingExpression() {
        vm.defineVariable("gold", ScriptType.I32, 100);

        assertThat(vm.evaluate("gold += 100; gold")).isEqualTo(200);
        assertThat(vm.evaluate("0.5 + 0.25")).isEqualTo(0.75f);
        assertThat(vm.evaluate("gold > 150")).isEqualTo(true);
        assertThat(vm.evaluate("\"a\" + \"b\"")).isEqualTo("ab");
        assertThat(vm.evaluate("print(\"hi\")")).isNull();
        assertThat(vm.evaluate("let x = 1;")).isNull();
        assertThat(vm.evaluate("if gold > 0 { print(\"positive\"); }")).isNull();
        assertThat(printed).containsExactly("hi", "positive");
    }

    @Test
    void aSnippetSeesTheEnginesDefinitions() {
        var engineWithDefinitions = metering.builder()
                .defineConstant("rules.maxLevel", ScriptType.I32, 20)
                .build();
        var vmOfEngine = engineWithDefinitions.newVm(_ -> {});

        assertThat(vmOfEngine.evaluate("rules.maxLevel - 1")).isEqualTo(19);
    }

    @Test
    void aHandleRelinksAfterAnIncompatibleRedefinitionOfADefinitionItUses() {
        vm.defineVariable("gold", ScriptType.I32, 10);
        var next = vm.snippet("gold + 1", IntSupplier.class);
        assertThat(next.getAsInt()).isEqualTo(11);

        // Read-only is another signature: the definition is retired, and the snippet must read the new cell.
        vm.defineReadOnlyVariable("gold", ScriptType.I32, 20);

        assertThat(next.getAsInt()).isEqualTo(21);
    }

    @Test
    void aHandleUsingAConstantReturnsTheNewResultAfterTheConstantIsRedefined() {
        vm.defineConstant("bonus", ScriptType.I32, 1);
        var withBonus = vm.snippet("bonus + 1", IntSupplier.class);
        assertThat(withBonus.getAsInt()).isEqualTo(2);

        vm.defineConstant("bonus", ScriptType.I32, 5);

        assertThat(withBonus.getAsInt()).isEqualTo(6);
    }

    @Test
    void aHandleKeepsWorkingAfterAnUnrelatedIncompatibleRedefinition() {
        vm.defineVariable("gold", ScriptType.I32, 10);
        vm.defineVariable("other", ScriptType.I32, 0);
        var next = vm.snippet("gold + 1", IntSupplier.class);
        assertThat(next.getAsInt()).isEqualTo(11);

        vm.defineVariable("other", ScriptType.STRING, "now a string");

        assertThat(next.getAsInt()).isEqualTo(11);
    }

    @Test
    void aCallThrowsWhileTheTextNoLongerCompilesAndWorksOnceTheDefinitionIsBack() {
        vm.defineVariable("bonus", ScriptType.I32, 2);
        var doubled = vm.snippet("bonus * 2", IntSupplier.class);
        assertThat(doubled.getAsInt()).isEqualTo(4);

        vm.defineVariable("bonus", ScriptType.STRING, "two");

        assertThatThrownBy(doubled::getAsInt)
                .isInstanceOf(CompilationException.class)
                .satisfies(exception -> assertThat(((CompilationException) exception).diagnostics())
                        .extracting(Diagnostic::code)
                        .containsExactly("E0202"));
        assertThatThrownBy(doubled::getAsInt).isInstanceOf(CompilationException.class);

        vm.defineVariable("bonus", ScriptType.I32, 3);

        assertThat(doubled.getAsInt()).isEqualTo(6);
    }

    @Test
    void compileErrorsAreThrownByTheMethodThatCompiles() {
        assertThatThrownBy(() -> vm.snippet("1 + 2", BooleanSupplier.class))
                .isInstanceOf(CompilationException.class)
                .hasMessageContaining("compilation of '<snippet>' failed with 1 error")
                .satisfies(exception -> assertThat(((CompilationException) exception).diagnostics())
                        .singleElement()
                        .satisfies(diagnostic -> {
                            assertThat(diagnostic.code()).isEqualTo("E0241");
                            assertThat(diagnostic.message())
                                    .isEqualTo("the snippet must produce a value of type 'bool' but produces 'i32'");
                        }));
        assertThatThrownBy(() -> vm.evaluate("unknown")).isInstanceOf(CompilationException.class);
    }

    @Test
    void aTrapIsThrownFromTheHandleWithTheSnippetsFrame() {
        vm.defineVariable("zero", ScriptType.I32, 0);
        var divide = vm.snippet("let ten = 10;\nten / zero", IntSupplier.class);

        assertThatThrownBy(divide::getAsInt).isInstanceOf(ScriptTrap.class).satisfies(exception -> {
            var trap = (ScriptTrap) exception;
            assertThat(trap.kind()).isEqualTo(TrapKind.INTEGER_DIVISION_BY_ZERO);
            assertThat(trap.scriptStackTrace())
                    .map(ScriptStackFrame::toString)
                    .containsExactly("<snippet> (<snippet>:2:5)");
        });
        assertThatThrownBy(() -> vm.evaluate("1 % zero")).isInstanceOf(ScriptTrap.class);
    }

    @Test
    void interfacesThatCannotCallASnippetAreRejected() {
        assertThatThrownBy(() -> vm.snippet("1", IntUnaryOperator.class))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("cannot call a snippet through java.util.function.IntUnaryOperator: its method "
                        + "applyAsInt must take no parameters and return a script type, but it takes parameters");
        assertThatThrownBy(() -> vm.snippet("\"text\"", Supplier.class))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("its return type java.lang.Object has no script type");
        assertThatThrownBy(() -> vm.snippet("1", String.class))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("cannot use java.lang.String as a host interface: it is not an interface");
    }

    @SuppressWarnings("NullAway")
    @Test
    void nullArgumentsAreRejected() {
        assertThatThrownBy(() -> vm.snippet((String) null, IntSupplier.class))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("text");
        assertThatThrownBy(() -> vm.snippet("1", null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("functionalInterface");
        assertThatThrownBy(() -> vm.snippet((CompiledSnippet) null, IntSupplier.class))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("snippet");
        assertThatThrownBy(() -> vm.evaluate(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("text");
        assertThatThrownBy(() -> engine.compileSnippet(null, vm.definitions()))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> engine.compileSnippet("1", null, vm.definitions()))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("resultType");
        assertThatThrownBy(() -> engine.compileSnippet("1", ScriptType.I32, null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("definitions");
    }

    @Test
    void aCompiledSnippetInstallsIntoEveryVmOfItsEngine() {
        vm.defineVariable("gold", ScriptType.I32, 10);
        var compiled = engine.compileSnippet("gold + 1", ScriptType.I32, vm.definitions());
        var other = engine.newVm(_ -> {});
        other.defineVariable("gold", ScriptType.I32, 41);

        assertThat(compiled.text()).isEqualTo("gold + 1");
        assertThat(compiled.resultType()).contains(ScriptType.I32);
        assertThat(compiled.warnings()).isEmpty();
        assertThat(compiled).hasToString("CompiledSnippet[i32: gold + 1]");
        assertThat(vm.snippet(compiled, IntSupplier.class).getAsInt()).isEqualTo(11);
        assertThat(other.snippet(compiled, IntSupplier.class).getAsInt()).isEqualTo(42);
    }

    @Test
    void aCompiledSnippetKeepsItsWarningsInSourceOrder() {
        var compiled = engine.compileSnippet("while true { }\n1", ScriptType.I32, vm.definitions());

        assertThat(compiled.warnings())
                .singleElement()
                .satisfies(warning -> assertThat(warning.code()).isEqualTo("W0002"));
    }

    @Test
    void aCompiledSnippetIsRejectedAfterADefinitionItUsesChanged() {
        vm.defineVariable("gold", ScriptType.I32, 10);
        var compiled = engine.compileSnippet("gold + 1", ScriptType.I32, vm.definitions());
        vm.defineVariable("gold", ScriptType.F32, 10f);

        assertThatThrownBy(() -> vm.snippet(compiled, IntSupplier.class))
                .isInstanceOf(DefinitionsChangedException.class)
                .hasMessage("global 'gold' changed from 'i32' to 'f32' since the snippet was compiled")
                .satisfies(exception -> assertThat(((DefinitionsChangedException) exception).definitionName())
                        .isEqualTo("gold"));
    }

    @Test
    void aCompiledSnippetIsRejectedByAnotherEnginesVm() {
        var compiled = engine.compileSnippet("1", ScriptType.I32, vm.definitions());
        var foreignVm = metering.builder().build().newVm(_ -> {});

        assertThatThrownBy(() -> foreignVm.snippet(compiled, IntSupplier.class))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("the snippet was compiled by another engine than this VM's");
    }

    @Test
    void aCompiledSnippetNeedsAnInterfaceReturningItsResultType() {
        var compiled = engine.compileSnippet("1", ScriptType.I32, vm.definitions());

        assertThatThrownBy(() -> vm.snippet(compiled, BooleanSupplier.class))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("the snippet was compiled for the result type 'i32', but the method of "
                        + "java.util.function.BooleanSupplier returns 'bool'");
        assertThatThrownBy(() -> vm.snippet(compiled, Runnable.class))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageEndingWith("returns 'void'");
    }

    @Test
    void anUntypedCompiledSnippetCannotGetAHandle() {
        var compiled = engine.compileSnippet("1", vm.definitions());

        assertThat(compiled.resultType()).isEmpty();
        assertThat(compiled).hasToString("CompiledSnippet[no stated type: 1]");
        assertThatThrownBy(() -> vm.snippet(compiled, IntSupplier.class))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("the snippet was compiled with no stated result type");
    }

    @Test
    void compileSnippetRejectsASnapshotOfAnotherEnginesVm() {
        var foreignDefinitions = metering.builder().build().newVm(_ -> {}).definitions();

        assertThatThrownBy(() -> engine.compileSnippet("1", ScriptType.I32, foreignDefinitions))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("the definitions were taken from a VM of another engine");
        assertThatThrownBy(() -> engine.compileSnippet("1", foreignDefinitions))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void compileSnippetReportsCompileErrors() {
        assertThatThrownBy(() -> engine.compileSnippet("let x = 1;", ScriptType.STRING, vm.definitions()))
                .isInstanceOf(CompilationException.class)
                .satisfies(exception -> assertThat(((CompilationException) exception).diagnostics())
                        .extracting(Diagnostic::message)
                        .containsExactly("the snippet must produce a value of type 'string' but produces no value"));
    }

    @Test
    void snippetsOfADeclaredClassReturnItsObjects() {
        var arena = metering.builder().declareClass(Hero.class).build();
        var arenaVm = arena.newVm(printed::add);
        var hero = new Hero();
        arenaVm.defineVariable("champion", ScriptType.of(Hero.class), hero);
        arenaVm.defineVariable("challenger", ScriptType.of(Hero.class).nullable(), null);

        assertThat(arenaVm.snippet("champion", HeroSnippet.class).get()).isSameAs(hero);
        assertThat(arenaVm.evaluate("champion")).isSameAs(hero);
        assertThat(arenaVm.evaluate("challenger")).isNull();
        assertThatThrownBy(() -> arenaVm.snippet("challenger", HeroSnippet.class))
                .isInstanceOf(CompilationException.class);
    }

    @Test
    void aSnippetCompiledForADeclaredClassOrItsNullableTypeInstallsIntoAHandleReturningTheClass() {
        var arena = metering.builder().declareClass(Hero.class).build();
        var arenaVm = arena.newVm(printed::add);
        var hero = new Hero();
        arenaVm.defineVariable("champion", ScriptType.of(Hero.class), hero);
        arenaVm.defineVariable("challenger", ScriptType.of(Hero.class).nullable(), hero);

        var exact = arena.compileSnippet("champion", ScriptType.of(Hero.class), arenaVm.definitions());
        var nullable =
                arena.compileSnippet("challenger", ScriptType.of(Hero.class).nullable(), arenaVm.definitions());

        assertThat(exact.resultType()).contains(ScriptType.of(Hero.class));
        assertThat(nullable.resultType()).contains(ScriptType.of(Hero.class).nullable());
        assertThat(arenaVm.snippet(exact, HeroSnippet.class).get()).isSameAs(hero);
        assertThat(arenaVm.snippet(nullable, HeroSnippet.class).get()).isSameAs(hero);
        assertThatThrownBy(() -> arena.compileSnippet("challenger", ScriptType.of(Hero.class), arenaVm.definitions()))
                .isInstanceOf(CompilationException.class);
        assertThatThrownBy(() -> arenaVm.snippet(exact, StringSnippet.class))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("the snippet was compiled for the result type '"
                        + ScriptType.of(Hero.class).name() + "'");
    }

    @Test
    void aSnippetCompiledForNullableStringInstallsIntoAHandleReturningAString() {
        vm.defineVariable("title", ScriptType.STRING.nullable(), null);
        var compiled = engine.compileSnippet("title", ScriptType.STRING.nullable(), vm.definitions());

        assertThat(vm.snippet(compiled, StringSnippet.class).get()).isNull();
        assertThatThrownBy(() -> engine.compileSnippet("title", ScriptType.STRING, vm.definitions()))
                .isInstanceOf(CompilationException.class);
    }

    /// A snippet typed with a record the engine maps to a struct returns a new instance of it (milestone 4 design
    /// 8.3), from a handle and from a snippet the engine compiled.
    @Test
    void aSnippetOfARecordTypeReturnsTheRecord() {
        var mapping = metering.builder().mapRecord(Position.class, "vec3").build();
        var mappingVm = mapping.newVm(printed::add);
        mappingVm.defineVariable("scale", ScriptType.F32, 2f);
        var text = "vec3(1.0, 2.0, 3.0) * scale";

        var compiled = mapping.compileSnippet(text, ScriptType.of(Position.class), mappingVm.definitions());

        assertThat(mappingVm.snippet(text, PositionSnippet.class).get()).isEqualTo(new Position(2, 4, 6));
        assertThat(mappingVm.snippet(compiled, PositionSnippet.class).get()).isEqualTo(new Position(2, 4, 6));
        assertThat(compiled.resultType()).contains(ScriptType.of(Position.class));
        assertThat(compiled).hasToString("CompiledSnippet[" + Position.class.getName() + ": " + text + "]");
    }

    /// A host interface with an `f32` result, which no JDK functional interface has.
    public interface FloatSnippet {
        float get();
    }

    /// A host interface with a `string` result: `Supplier<String>` returns an `Object` once erased.
    public interface StringSnippet {
        String get();
    }

    /// A host interface returning a declared class.
    public interface HeroSnippet {
        Hero get();
    }

    /// A host interface returning a record mapped to `vec3`.
    public interface PositionSnippet {
        Position get();
    }
}
