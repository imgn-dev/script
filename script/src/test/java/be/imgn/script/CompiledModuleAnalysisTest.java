package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.util.List;
import org.junit.jupiter.api.Test;

/// The analysis of a compiled source (design 3.8): [CompiledModule#analysis()] and
/// [CompilationException#analyses()] equal what [Engine#analyze(Source, VmDefinitions)] gives for the same source
/// against the same definitions, tokens, tree, diagnostics, symbols and completions, from `compile`, `compileAll`,
/// `compileReload`, `Vm.load` and `Vm.loadAll`.
class CompiledModuleAnalysisTest {

    private static final Source COMBAT = Source.of("combat.script", """
            /// The damage of a hit.
            export struct Damage { amount: i32 }

            export fn hit(power: i32) -> Damage { return Damage { amount: power * 2 }; }
            """);

    private static final Source GAME = Source.of("game.script", """
            import combat;
            from combat import Damage;

            let unused = 1;
            var total = limit;

            fn strike(power: i32) -> i32 {
                let damage = combat.hit(power);
                let label = "hit ${damage.amount}";
                total = total + damage.amount + label.length;
                return total;
            }
            """);

    private static final Source BROKEN = Source.of("broken.script", """
            // a comment
            let name = "Sword";
            fn f() -> i32 { return name; }
            """);

    private final Engine engine =
            Engine.builder().defineConstant("limit", ScriptType.I32, 5).build();
    private final Vm vm = engine.newVm(text -> {});

    @Test
    void theAnalysisOfACompiledModuleIsTheOneAnalyzeGives() {
        var definitions = vm.definitions();

        var compiled = engine.compile(COMBAT, definitions);

        assertSameAnalysis(compiled.analysis(), engine.analyze(COMBAT, definitions));
        assertThat(compiled.analysis()).isSameAs(compiled.analysis());
    }

    @Test
    void theAnalysesOfABatchAreThoseAgainstTheModulesCompiledBeforeEach() {
        var modules = engine.compileAll(List.of(GAME, COMBAT), vm.definitions());
        vm.install(modules.get(0));

        assertThat(modules).extracting(CompiledModule::moduleName).containsExactly("combat", "game");
        assertSameAnalysis(modules.get(1).analysis(), engine.analyze(GAME, vm.definitions()));
        assertThat(modules.get(1).analysis().diagnostics())
                .singleElement()
                .satisfies(warning -> assertThat(warning.severity()).isEqualTo(Diagnostic.Severity.WARNING));
    }

    @Test
    void theModulesOfVmLoadAndLoadAllAndOfAReloadHaveTheirAnalyses() {
        var empty = vm.definitions();
        var combat = vm.load(COMBAT);
        var withCombat = vm.definitions();
        var game = vm.loadAll(List.of(GAME)).getFirst();
        var reloaded = engine.compileReload(List.of(GAME), vm.definitions()).getFirst();

        assertSameAnalysis(combat.analysis(), engine.analyze(COMBAT, empty));
        assertSameAnalysis(game.analysis(), engine.analyze(GAME, withCombat));
        assertSameAnalysis(reloaded.analysis(), engine.analyze(GAME, withCombat));
    }

    @Test
    void aCompilationExceptionHasTheAnalysesOfTheSourcesCompiled() {
        var definitions = vm.definitions();

        var single = catchThrowableOfType(CompilationException.class, () -> engine.compile(BROKEN, definitions));
        var batch = catchThrowableOfType(
                CompilationException.class, () -> engine.compileAll(List.of(BROKEN, COMBAT), definitions));
        var loaded = catchThrowableOfType(CompilationException.class, () -> vm.load(BROKEN));

        var expected = engine.analyze(BROKEN, definitions);
        assertThat(single.analyses()).singleElement().satisfies(analysis -> assertSameAnalysis(analysis, expected));
        assertThat(loaded.analyses()).singleElement().satisfies(analysis -> assertSameAnalysis(analysis, expected));
        assertThat(batch.analyses())
                .extracting(analysis -> analysis.source().name())
                .containsExactly("broken.script", "combat.script");
        assertSameAnalysis(batch.analyses().getFirst(), expected);
        assertThat(expected.diagnostics()).isNotEmpty();
    }

    @Test
    void aSourceOfABatchThatIsNotCompiledHasNoAnalysis() {
        var importer = Source.of("importer.script", "import broken;");

        var thrown = catchThrowableOfType(
                CompilationException.class, () -> engine.compileAll(List.of(importer, BROKEN), vm.definitions()));

        assertThat(thrown.analyses())
                .extracting(analysis -> analysis.source().name())
                .containsExactly("broken.script");
    }

    @Test
    void aSnippetsCompilationExceptionHasNoAnalysis() {
        var thrown = catchThrowableOfType(
                CompilationException.class, () -> engine.compileSnippet("1 +", ScriptType.I32, vm.definitions()));

        assertThat(thrown.analyses()).isEmpty();
    }

    /// Asserts that `actual` has the tokens, the tree and the diagnostics of `expected`, and the same symbol and
    /// completions at every position of the source.
    private static void assertSameAnalysis(SourceAnalysis actual, SourceAnalysis expected) {
        assertThat(actual.source()).isEqualTo(expected.source());
        assertThat(actual.tokens()).isEqualTo(expected.tokens());
        assertThat(actual.syntaxTree()).isEqualTo(expected.syntaxTree());
        assertThat(actual.diagnostics()).isEqualTo(expected.diagnostics());
        var lines = expected.source().text().split("\n", -1);
        for (var line = 1; line <= lines.length; line++) {
            for (var column = 1; column <= lines[line - 1].length() + 1; column++) {
                assertThat(actual.symbolAt(line, column))
                        .as("the symbol at %d:%d", line, column)
                        .isEqualTo(expected.symbolAt(line, column));
                assertThat(actual.completionsAt(line, column))
                        .as("the completions at %d:%d", line, column)
                        .isEqualTo(expected.completionsAt(line, column));
            }
        }
    }
}
