package be.imgn.script;

import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.assertj.core.api.Assertions.tuple;

import java.lang.invoke.MethodHandles;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

/// The definitions limited to the modules under given prefixes
/// ([Engine.Builder#restrictDeclaration(String, String...)]): what each module sees on every path that compiles it,
/// types reached through other modules, snippets, and the accessors and checks of the setting; a refused import
/// reported once. Also the engine a compiled module names ([CompiledModule#engine()]). Public, so that the classes
/// nested in it can be declared.
public class DeclarationRulesTest {

    private static final Engine ENGINE = Engine.builder()
            .declareClass(WorldRandom.class)
            .declareClass(GameplayRandom.class)
            .declareStruct(Cell.class)
            .defineConstant("world.seed", ScriptType.I32, 7)
            .defineFunction("world.size", MethodHandles.constant(int.class, 9))
            .defineConstant("rate", ScriptType.I32, 3)
            .restrictDeclaration("WorldRandom", "generation")
            .restrictDeclaration("world", "generation.")
            .restrictDeclaration("Cell", "generation", "balance")
            .restrictDeclaration("GameplayRandom", "skills")
            .build();

    private static final Source ZONES = Source.of("generation/zones.script", """
            export fn roll() -> i32 { return new WorldRandom().next() + world.seed + world.size() + rate; }
            export fn cell() -> Cell { return Cell { size: 2 }; }
            """);

    private static final Source FIRE =
            Source.of("skills/fire.script", "export fn roll() -> i32 { return new GameplayRandom().next() + rate; }\n");

    private final List<String> printed = new ArrayList<>();

    /// Creates the test; public, as the class is.
    public DeclarationRulesTest() {}

    @Test
    void eachModuleSeesTheDefinitionsItsPrefixesAllow() {
        var vm = ENGINE.newVm(printed::add);

        vm.loadAll(List.of(ZONES, FIRE));

        assertThat(vm.call("generation.zones", "roll")).isEqualTo(23);
        assertThat(vm.call("skills.fire", "roll")).isEqualTo(9);
        assertUnknown(vm, "skills/aim.script", "fn f(r: WorldRandom) {}\n", "E0229", "unknown type 'WorldRandom'");
        assertUnknown(
                vm, "skills/aim.script", "print(new WorldRandom().next());\n", "E0229", "unknown type 'WorldRandom'");
        assertUnknown(vm, "skills/aim.script", "print(world.seed);\n", "E0201", "unknown name 'world'");
        assertUnknown(vm, "skills/aim.script", "print(world.size());\n", "E0201", "unknown name 'world'");
        assertUnknown(vm, "skills/aim.script", "let c = Cell { size: 1 };\n", "E0229", "unknown type 'Cell'");
        assertUnknown(vm, "generations.script", "print(world.seed);\n", "E0201", "unknown name 'world'");
        assertUnknown(
                vm, "generation/a.script", "fn f(r: GameplayRandom) {}\n", "E0229", "unknown type 'GameplayRandom'");
        vm.load(Source.of("balance.script", "export fn cell() -> Cell { return Cell { size: rate }; }\n"));
    }

    @Test
    void aHiddenNameIsHiddenOnEveryCompilePath() {
        var vm = ENGINE.newVm(printed::add);
        var definitions = vm.definitions();
        var aim = Source.of("skills/aim.script", "export fn roll() -> i32 { return world.seed; }\n");

        assertHidden(() -> ENGINE.compile(aim, definitions));
        assertHidden(() -> ENGINE.compileAll(List.of(aim), definitions));
        assertHidden(() -> ENGINE.compileReload(List.of(aim), definitions));
        assertHidden(() -> vm.load(aim));
        assertHidden(() -> vm.loadAll(List.of(aim)));
        assertHidden(() -> vm.reload(List.of(aim)));
        assertThat(ENGINE.analyze(aim, definitions).diagnostics())
                .extracting(Diagnostic::code)
                .containsExactly("E0201");
        ENGINE.compile(Source.of("generation/aim.script", aim.text()), definitions);
    }

    @Test
    void anEditorNeitherCompletesNorResolvesAHiddenName() {
        var definitions = ENGINE.definitions();
        var text = "fn f() -> i32 { return rate; }\n";

        var hidden = ENGINE.analyze(Source.of("skills/aim.script", text), definitions);
        var seen = ENGINE.analyze(Source.of("generation/aim.script", text), definitions);

        assertThat(hidden.completionsAt(1, 24))
                .extracting(SymbolInfo::name)
                .contains("rate", "GameplayRandom")
                .doesNotContain("world", "WorldRandom", "Cell");
        assertThat(seen.completionsAt(1, 24))
                .extracting(SymbolInfo::name)
                .contains("rate", "world", "WorldRandom", "Cell")
                .doesNotContain("GameplayRandom");
        var analysis = ENGINE.analyze(Source.of("skills/aim.script", "print(world.seed);\n"), definitions);
        assertThat(analysis.symbolAt(1, 7)).isEmpty();
        assertThat(ENGINE.analyze(Source.of("generation/aim.script", "print(world.seed);\n"), definitions)
                        .symbolAt(1, 13))
                .isPresent();
    }

    @Test
    void aSnippetSeesEverythingOutsideAModuleAndWhatItsModuleSeesInside() {
        var vm = ENGINE.newVm(printed::add);
        vm.loadAll(List.of(ZONES, FIRE));

        assertThat(vm.evaluate("world.seed + new GameplayRandom().next()")).isEqualTo(13);
        assertThat(vm.evaluateInModule("generation.zones", "world.seed")).isEqualTo(7);
        var failure = catchThrowableOfType(
                CompilationException.class, () -> vm.evaluateInModule("skills.fire", "world.seed"));
        assertThat(failure.diagnostics()).extracting(Diagnostic::code).containsExactly("E0201");
    }

    @Test
    void aTypeReachesAModuleThatCannotNameItThroughAnExport() {
        var vm = ENGINE.newVm(printed::add);
        vm.load(ZONES);
        var user = Source.of(
                "skills/user.script",
                "import generation.zones;\nexport fn size() -> i32 { let c = zones.cell(); return c.size; }\n");

        vm.load(user);
        var naming = catchThrowableOfType(
                CompilationException.class,
                () -> vm.load(
                        Source.of("skills/namer.script", "import generation.zones;\nlet c: Cell = zones.cell();\n")));

        assertThat(vm.call("skills.user", "size")).isEqualTo(2);
        assertThat(naming.diagnostics()).extracting(Diagnostic::code).containsExactly("E0229");
    }

    @Test
    void aModuleMayDeclareAHiddenNameButNotPublishIt() {
        var vm = ENGINE.newVm(printed::add);

        vm.load(Source.of("skills/own.script", "struct WorldRandom { x: i32 }\nlet world = 2;\nprint(world);\n"));
        var failure = catchThrowableOfType(
                CompilationException.class,
                () -> vm.load(Source.of("skills/publisher.script", "export global fn world() -> i32 { return 1; }\n")));

        assertThat(printed).containsExactly("2");
        assertThat(failure.diagnostics())
                .extracting(Diagnostic::code, Diagnostic::message)
                .containsExactly(tuple("E0306", "'world' is a namespace in the global scope"));
    }

    @Test
    void oneEngineCompilesASharedModuleOnceAndKeepsTwoClassesApart() {
        var engine = Engine.builder()
                .declareClass(WorldRandom.class)
                .declareClass(GameplayRandom.class)
                .restrictImports("generation", "generation", "balance")
                .restrictDeclaration("WorldRandom", "generation")
                .restrictDeclaration("GameplayRandom", "skills")
                .build();
        var balance = Source.of("balance.script", "export const RATE = 2;\nlet SPARE = 1;\n");
        var zones = Source.of(
                "generation/zones.script",
                "import balance;\nexport fn roll() -> i32 { return new WorldRandom().next() * balance.RATE; }\n");
        var fire = Source.of(
                "skills/fire.script",
                "import balance;\nexport fn roll() -> i32 { return new GameplayRandom().next() * balance.RATE; }\n");
        var vm = engine.newVm(printed::add);

        var modules = vm.loadAll(List.of(fire, zones, balance));

        assertThat(modules)
                .extracting(CompiledModule::moduleName)
                .containsExactly("balance", "generation.zones", "skills.fire");
        assertThat(modules.stream().flatMap(module -> module.warnings().stream()))
                .extracting(Diagnostic::code)
                .containsExactly("W0009");
        assertThat(vm.call("generation.zones", "roll")).isEqualTo(8);
        assertThat(vm.call("skills.fire", "roll")).isEqualTo(12);
    }

    @Test
    void aRefusedImportOfAModuleNowhereToBeFoundIsReportedOnce() {
        var engine =
                Engine.builder().restrictImports("generation", "generation").build();
        var zones = Source.of("generation/zones.script", "import combat;\nfrom combat import hit;\n");

        var failure = catchThrowableOfType(
                CompilationException.class, () -> engine.compileAll(List.of(zones), engine.definitions()));

        assertThat(failure.diagnostics())
                .extracting(
                        Diagnostic::code,
                        diagnostic -> requireNonNull(diagnostic.location()).line())
                .containsExactly(tuple("E0319", 1), tuple("E0319", 2));
    }

    @Test
    void theRulesAreListedAndTheirArgumentsChecked() {
        var engine = Engine.builder()
                .defineConstant("a.b", ScriptType.I32, 1)
                .restrictDeclaration("a", "x")
                .restrictDeclaration("a.b", "y.", "z")
                .restrictDeclaration("a", "w")
                .build();

        assertThat(Engine.create().declarationRules()).isEmpty();
        assertThat(engine.declarationRules())
                .containsExactly(Map.entry("a", List.of("x", "w")), Map.entry("a.b", List.of("y", "z")));
        assertThatThrownBy(() -> engine.declarationRules().clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThat(ENGINE.declarationRules()).containsKeys("WorldRandom", "world", "Cell", "GameplayRandom");
        assertThatThrownBy(() ->
                        Engine.builder().restrictDeclaration("nothing", "x").build())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("cannot restrict 'nothing': the engine defines nothing at that path nor under it");
        assertThatThrownBy(() -> Engine.builder().restrictDeclaration("a..b", "x"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Engine.builder().restrictDeclaration("a", "fn"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("'fn' is not a valid module prefix");
    }

    // Passing null on purpose, to check that the public API rejects it.
    @SuppressWarnings("NullAway")
    @Test
    void nullArgumentsAreRefused() {
        var builder = Engine.builder();

        assertThatThrownBy(() -> builder.restrictDeclaration(null, "a")).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> builder.restrictDeclaration("a", (String[]) null))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> builder.restrictDeclaration("a", "b", null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void aCompiledModuleNamesTheEngineThatCompiledIt() {
        var other = Engine.create();
        var source = Source.of("m.script", "export fn one() -> i32 { return 1; }\n");

        var ours = ENGINE.compile(source, ENGINE.definitions());
        var theirs = other.compile(source, other.definitions());

        assertThat(ours.engine()).isSameAs(ENGINE).isNotSameAs(other);
        assertThat(theirs.engine()).isSameAs(other).isNotSameAs(ENGINE);
    }

    private static void assertUnknown(Vm vm, String name, String text, String code, String message) {
        var failure = catchThrowableOfType(CompilationException.class, () -> vm.load(Source.of(name, text)));
        assertThat(failure.diagnostics())
                .extracting(Diagnostic::code, Diagnostic::message)
                .as(name + ": " + text)
                .containsExactly(tuple(code, message));
    }

    private static void assertHidden(Executable compilation) {
        var failure = catchThrowableOfType(CompilationException.class, compilation::execute);
        assertThat(failure.diagnostics())
                .extracting(Diagnostic::code, Diagnostic::message)
                .containsExactly(tuple("E0201", "unknown name 'world'"));
    }

    /// The generator of the modules that generate zones.
    public static final class WorldRandom {

        /// Creates a generator.
        public WorldRandom() {}

        /// Returns the next draw.
        public int next() {
            return 4;
        }
    }

    /// The generator of the modules of gameplay.
    public static final class GameplayRandom {

        /// Creates a generator.
        public GameplayRandom() {}

        /// Returns the next draw.
        public int next() {
            return 6;
        }
    }

    /// A struct the generation and balance modules see.
    ///
    /// @param size its size
    public record Cell(int size) {}
}
