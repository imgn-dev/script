package be.imgn.script.docs.examples.snippets;

import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.CompilationException;
import be.imgn.script.Engine;
import be.imgn.script.ScriptTrap;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.Vm;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;

class SnippetsExamplesTest {

    private final Engine engine = Engine.create();
    private final Vm vm = engine.newVm(_ -> {});
    private final Dialogue dialogue = new Dialogue(vm);

    SnippetsExamplesTest() {
        Dialogue.define(vm);
    }

    @Test
    void theDialogueShowsTheLinesWhoseConditionsHold() {
        dialogue.addLine("Will you pay for news?", "party.gold >= 50");
        dialogue.addLine("You look trustworthy.", "roll(20) + character.current.MOD >= 12");
        assertThat(dialogue.available()).containsExactly("You look trustworthy.");

        vm.variable("party.gold").setInt(60);

        assertThat(dialogue.available()).contains("Will you pay for news?");
    }

    @Test
    void aConditionWithAMistakeIsReportedWhenItsLineIsAdded() {
        dialogue.addLine("Hello.", "party.gold >= 50");
        dialogue.addLine("Rich!", "party.gold >= \"fifty\"");

        assertThat(dialogue.problems()).singleElement().satisfies(problem -> {
            assertThat(problem.code()).isEqualTo("E0202");
            assertThat(requireNonNull(problem.location()).line()).isEqualTo(1);
        });
        assertThat(dialogue.available()).isEmpty();
    }

    @Test
    void aTrapInASnippetNamesTheSnippet() {
        var share = vm.snippet("let heroes = 0; party.gold / heroes > 1", BooleanSupplier.class);

        assertThatThrownBy(share::getAsBoolean)
                .isInstanceOfSatisfying(
                        ScriptTrap.class,
                        trap -> assertThat(trap.scriptStackTrace().getFirst().moduleName())
                                .isEqualTo("<snippet>"));
    }

    @Test
    void anUntypedEvaluationReturnsTheValueBoxed() {
        assertThat(vm.evaluate("party.gold += 100; party.gold")).isEqualTo(130);
        assertThat(vm.evaluate("party.gold += 100;")).isNull();
    }

    @Test
    void aSnippetDeclaresNoFunctionImportsNothingAndDoesNotSubscribe() {
        vm.load(Source.of("hunt.script", "export fn wolves() -> i32 { return 3; }"));

        assertThatThrownBy(() -> vm.evaluate("fn twice(x: i32) -> i32 { return x * 2; } twice(2)"))
                .isInstanceOf(CompilationException.class);
        assertThatThrownBy(() -> vm.evaluate("import hunt; hunt.wolves()")).isInstanceOf(CompilationException.class);
        assertThatThrownBy(() -> vm.evaluate("hunt.wolves()")).isInstanceOf(CompilationException.class);
        assertThat(vm.evaluateInModule("hunt", "wolves()")).isEqualTo(3);
    }

    @Test
    void aPrecompiledConditionRunsOnTheVm() throws Exception {
        try (var executor = Executors.newSingleThreadExecutor()) {
            var condition = dialogue.precompile(engine, "party.gold < 50", executor);

            assertThat(condition.getAsBoolean()).isTrue();
        }
    }

    @Test
    void aHandleCompilesAgainWhenADefinitionItUsesChangesType() {
        var rich = vm.snippet("party.gold >= 50", BooleanSupplier.class);
        assertThat(rich.getAsBoolean()).isFalse();

        vm.defineVariable("party.gold", ScriptType.STRING, "plenty");

        assertThatThrownBy(rich::getAsBoolean).isInstanceOf(CompilationException.class);
        vm.defineVariable("party.gold", ScriptType.I32, 70);
        assertThat(rich.getAsBoolean()).isTrue();
    }

    @Test
    void aModuleReplacesTheGamesFunctionOnlyWithItsPermission() {
        var roll = vm.snippet("roll(20) == 20", BooleanSupplier.class);
        var source = Source.of("loadedDice.script", "export global fn roll(sides: i32) -> i32 { return sides; }");
        assertThatThrownBy(() -> vm.load(source)).isInstanceOf(CompilationException.class);

        dialogue.allowLoadedDice();
        vm.load(source);

        assertThat(roll.getAsBoolean()).isTrue();
        assertThat(vm.definingModule("roll")).contains("loadedDice");
        assertThatThrownBy(() -> vm.defineFunction("roll", BooleanSupplier.class, () -> true))
                .isInstanceOf(IllegalStateException.class);
    }
}
