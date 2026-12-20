package be.imgn.script.docs.examples.tooling;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Engine;
import be.imgn.script.Source;
import be.imgn.script.SymbolInfo;
import be.imgn.script.Vm;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.Test;

class ToolingExamplesTest {

    private final List<String> printed = new ArrayList<>();
    private final Engine engine = Engine.builder().timing(true).build();
    private final Vm vm = engine.newVm(printed::add);
    private final DevTools tools = new DevTools(engine, vm);

    ToolingExamplesTest() {
        vm.load(Source.of("hero.script", script("hero.script")));
    }

    @Test
    void theEditorListsTheProblemsOfTheEditedSource() {
        var edited = script("hero.script").replace("gold += amount;", "gold += amount * 1.5;");

        var analysis = tools.analyze("hero.script", edited);

        assertThat(DevTools.problems(analysis))
                .containsExactly("hero.script:15:13: error E0202: operator '*' cannot be applied to 'i32' and 'f32'");
        assertThat(analysis.diagnostics().getFirst().render()).isEqualTo("""
                error[E0202]: operator '*' cannot be applied to 'i32' and 'f32'
                  --> hero.script:15:13
                   |
                15 |     gold += amount * 1.5;
                   |             ^^^^^^^^^^^^
                """);
    }

    @Test
    void theTextsOfAModuleComeFromTheAnalysisOfItsCompilation() {
        var module = engine.compile(Source.of("hero.script", script("hero.script")), engine.definitions());

        assertThat(DevTools.texts(module)).containsExactly("11: The hero wakes up");
    }

    @Test
    void theEditorShowsSymbolsAndCompletions() {
        var analysis = tools.analyze("hero.script", script("hero.script"));

        assertThat(DevTools.hover(analysis, 19, 5)).isEqualTo("MODULE_VARIABLE position: Position");
        assertThat(DevTools.hover(analysis, 15, 5)).isEqualTo("MODULE_VARIABLE gold: i32");
        assertThat(DevTools.hover(analysis, 18, 1)).isEmpty();
        assertThat(analysis.symbolAt(15, 5).flatMap(SymbolInfo::definition))
                .hasValueSatisfying(location -> assertThat(location.line()).isEqualTo(6));

        var typing = tools.analyze(
                "hero.script", script("hero.script").replace("position.x += dx;", "position.x += dx;\n    position.x"));
        assertThat(DevTools.complete(typing, 20, 15)).containsExactly("x", "y");
        assertThat(DevTools.complete(typing, 20, 5)).startsWith("dx", "Position", "rest", "loot", "walk", "sleep");
    }

    @Test
    void theConsoleShowsValuesTrapsAndErrors() {
        vm.call("hero", "loot", 12);

        assertThat(tools.console("hero", "gold += 5; gold")).isEqualTo("17 : i32");
        assertThat(tools.console("hero", "position")).isEqualTo("Position { x: 0.0, y: 0.0 } : Position");
        assertThat(tools.console("hero", "gold / 0")).isEqualTo("trap: integer division by zero");
        assertThat(tools.console("hero", "gold + true")).isEqualTo("""
                error[E0202]: operator '+' cannot be applied to 'i32' and 'bool'
                 --> <snippet>:1:1
                  |
                1 | gold + true
                  | ^^^^^^^^^^^
                """);
        assertThat(vm.faultCount("hero")).isZero();
    }

    @Test
    void aWatchReportsEachChangeOnce() {
        var watch = tools.watch("hero", "position.x");

        vm.call("hero", "walk", 1.5f);
        vm.call("hero", "loot", 3);
        vm.call("hero", "walk", 2.0f);
        watch.cancel();
        vm.call("hero", "walk", 2.0f);

        assertThat(tools.changes()).containsExactly("position.x = 1.5 : f32", "position.x = 3.5 : f32");
    }

    @Test
    void theProfilerAndTheCoroutineListShowWhatRuns() {
        vm.call("hero", "sleep");
        vm.call("hero", "loot", 1);

        assertThat(tools.profile()).singleElement().asString().startsWith("hero: 3 calls, ");
        assertThat(tools.profile()).isEmpty();
        assertThat(tools.coroutines()).containsExactly("hero.rest from hero: waiting 8.0 s at hero.script:10");
        assertThat(vm.entryPointTimings()).isEmpty();
    }

    @Test
    void theReferenceListsWhatScriptsReachWithTheGamesDescriptions() {
        assertThat(ModdingReference.reference(ModdingReference.engine())).isEqualTo("""
                # Modding API

                ## Functions

                - `dice.roll: fn(i32) -> i32`: Rolls a die of that many sides.

                ## Constants

                - `rules.maxLevel: i32`: The highest level a hero reaches.

                ## Events

                - `on night.fell()`: Raised when night falls.

                ## Lantern

                A lantern a hero carries.

                - `new() -> Lantern`
                - `burn(amount: i32)`: Burns some oil; a lantern never holds less than none.
                - `oil() -> i32`: The oil left.
                """);
    }

    static String script(String name) {
        try (var in = Objects.requireNonNull(ToolingExamplesTest.class.getResourceAsStream(name), name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
