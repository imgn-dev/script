package be.imgn.script;

import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.assertj.core.api.Assertions.tuple;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

/// The settings that forbid modules state of their own ([Engine.Builder#moduleState(boolean)]), `global`
/// declarations ([Engine.Builder#globalDeclarations(boolean)]) and imports outside a rule
/// ([Engine.Builder#restrictImports(String, String...)]): their accessors, their checks of arguments, and their
/// errors on every path that compiles a module. The script suite's `modules/rules/` covers the forms.
class ModuleRulesTest {

    private static final Engine RESTRICTED = Engine.builder()
            .moduleState(false)
            .globalDeclarations(false)
            .restrictImports("generation.", "generation", "balance.")
            .build();

    private static final Source COMBAT = Source.of("combat.script", "export fn hit() -> i32 { return 1; }\n");
    private static final Source BALANCE = Source.of("balance.script", "export const RATE = 2;\n");
    private static final Source ZONES = Source.of(
            "generation/zones.script", "import balance;\nimport combat;\nexport fn size() -> i32 { return 3; }\n");

    private final List<String> printed = new ArrayList<>();

    @Test
    void anEngineAllowsEverythingUnlessBuiltOtherwise() {
        var engine = Engine.create();

        assertThat(engine.moduleState()).isTrue();
        assertThat(engine.globalDeclarations()).isTrue();
        assertThat(engine.importRules()).isEmpty();
        assertThat(RESTRICTED.moduleState()).isFalse();
        assertThat(RESTRICTED.globalDeclarations()).isFalse();
        assertThat(RESTRICTED.importRules()).containsExactly(Map.entry("generation", List.of("generation", "balance")));
    }

    @Test
    void rulesOfOnePrefixAddUpAndMayAllowNothing() {
        var engine = Engine.builder()
                .restrictImports("generation", "balance")
                .restrictImports("tools")
                .restrictImports("generation.", "generation", "balance.")
                .build();

        assertThat(engine.importRules())
                .containsExactly(
                        Map.entry("generation", List.of("balance", "generation")), Map.entry("tools", List.of()));
        assertThatThrownBy(() -> engine.importRules().clear()).isInstanceOf(UnsupportedOperationException.class);
        var vm = engine.newVm(printed::add);
        vm.load(COMBAT);
        var failure = catchThrowableOfType(
                CompilationException.class, () -> vm.load(Source.of("tools.script", "import combat;\n")));
        assertThat(failure.diagnostics())
                .extracting(Diagnostic::message)
                .containsExactly("module 'tools' may not import 'combat': this engine lets the modules of 'tools'"
                        + " import no module");
    }

    // Passing null on purpose, to check that the public API rejects it.
    @SuppressWarnings("NullAway")
    @Test
    void theArgumentsAreChecked() {
        var builder = Engine.builder();

        assertThatThrownBy(() -> builder.restrictImports(null, "a")).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> builder.restrictImports("a", (String[]) null))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> builder.restrictImports("a", "b", null)).isInstanceOf(NullPointerException.class);
        for (var prefix : List.of("", ".", "a..b", "a..", ".a", "fn", "a.1b", "a b")) {
            assertThatThrownBy(() -> builder.restrictImports(prefix))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("'" + prefix + "' is not a valid module prefix: it must be identifiers separated by"
                            + " '.', none of them a keyword, optionally followed by '.'");
            assertThatThrownBy(() -> builder.restrictImports("a", prefix)).isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(builder.build().importRules()).isEmpty();
    }

    @Test
    void aRefusedImportFailsOnEveryCompilePath() {
        var vm = RESTRICTED.newVm(printed::add);
        vm.loadAll(List.of(COMBAT, BALANCE));
        var definitions = vm.definitions();

        assertRefusedImport(() -> RESTRICTED.compile(ZONES, definitions));
        assertRefusedImport(() -> RESTRICTED.compileAll(List.of(ZONES), definitions));
        assertRefusedImport(() -> RESTRICTED.compileReload(List.of(ZONES), definitions));
        assertRefusedImport(() -> vm.load(ZONES));
        assertRefusedImport(() -> vm.loadAll(List.of(ZONES)));
        assertRefusedImport(() -> vm.reload(List.of(ZONES)));
        assertThat(RESTRICTED.analyze(ZONES, definitions).diagnostics())
                .extracting(
                        Diagnostic::code,
                        diagnostic -> requireNonNull(diagnostic.location()).line())
                .containsExactly(tuple("E0319", 2));
    }

    @Test
    void aSharedModuleCompiledOnceInABatchReportsItsRefusedImportOnce() {
        var vm = RESTRICTED.newVm(printed::add);
        vm.load(COMBAT);
        var shared = Source.of("generation/shared.script", "import combat;\nexport fn one() -> i32 { return 1; }\n");
        var first = Source.of("generation/first.script", "import generation.shared;\n");
        var second = Source.of("generation/second.script", "import generation.shared;\n");

        var failure = catchThrowableOfType(
                CompilationException.class,
                () -> RESTRICTED.compileAll(List.of(first, shared, second), vm.definitions()));

        assertThat(failure.diagnostics())
                .extracting(Diagnostic::code, Diagnostic::message)
                .containsExactly(tuple(
                        "E0319",
                        "module 'generation.shared' may not import 'combat': this engine lets the modules of"
                                + " 'generation' import only the modules of 'generation' and 'balance'"));
    }

    @Test
    void aModuleThatUsesANameAnotherModuleTriedToPublishDoesNotCompile() {
        var vm = RESTRICTED.newVm(printed::add);
        var waves = Source.of("waves.script", "export global fn spawnWave(size: i32) -> i32 { return size; }\n");
        var user = Source.of("user.script", "print(spawnWave(2));\n");

        var refused = catchThrowableOfType(CompilationException.class, () -> vm.load(waves));
        var unknown = catchThrowableOfType(CompilationException.class, () -> vm.load(user));

        assertThat(refused.diagnostics()).extracting(Diagnostic::code).containsExactly("E0318");
        assertThat(requireNonNull(refused.diagnostics().getFirst().location()).column())
                .isEqualTo(8);
        assertThat(unknown.diagnostics()).extracting(Diagnostic::code).containsExactly("E0201");
        assertThatThrownBy(() -> vm.exports("waves")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void moduleStateIsRefusedOnEveryCompilePathAndAllowedByDefault() {
        var vm = RESTRICTED.newVm(printed::add);
        var counter =
                Source.of("counter.script", "var count = 0;\nexport fn bump() -> i32 { count += 1; return count; }\n");

        var failure = catchThrowableOfType(CompilationException.class, () -> vm.load(counter));
        var analysis = RESTRICTED.analyze(counter, vm.definitions());
        Engine.create().newVm(printed::add).load(counter);

        assertThat(failure.diagnostics()).extracting(Diagnostic::code).containsExactly("E0316");
        assertThat(analysis.diagnostics()).extracting(Diagnostic::code).containsExactly("E0316");
    }

    private static void assertRefusedImport(Executable compilation) {
        var failure = catchThrowableOfType(CompilationException.class, compilation::execute);
        assertThat(failure.diagnostics())
                .extracting(
                        Diagnostic::code,
                        Diagnostic::message,
                        diagnostic -> requireNonNull(diagnostic.location()).column())
                .containsExactly(tuple(
                        "E0319",
                        "module 'generation.zones' may not import 'combat': this engine lets the modules of"
                                + " 'generation' import only the modules of 'generation' and 'balance'",
                        8));
    }
}
