package be.imgn.script;

import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.assertj.core.api.Assertions.tuple;

import be.imgn.script.internal.runtime.VmInvariants;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.function.IntSupplier;
import org.junit.jupiter.api.Test;

/// Sources compiled and loaded together (milestone 6 design 6.4): [Engine#compileAll(List, VmDefinitions)]
/// orders them by their imports, reports cycles, and reports every source's errors at once; [Vm#loadAll(List)]
/// installs them in that order and stops at the first trap.
class ModuleBatchesTest {

    private final List<String> printed = new ArrayList<>();
    private final Engine engine = Engine.create();
    private final Vm vm = engine.newVm(printed::add);

    @Test
    void sourcesAreOrderedAfterTheSourcesTheyImport() {
        var compiled = engine.compileAll(
                List.of(
                        source("c", "export fn base() -> i32 { return 1; }"),
                        source("a", "import b;\nexport fn top() -> i32 { return b.middle() + 1; }"),
                        source("b", "import c;\nexport fn middle() -> i32 { return c.base() + 1; }")),
                vm.definitions());

        assertThat(compiled).extracting(CompiledModule::moduleName).containsExactly("c", "b", "a");
        compiled.forEach(vm::install);
        assertThat(vm.function("a", "top", IntSupplier.class).getAsInt()).isEqualTo(3);
    }

    /// Among the sources free to come next, the one whose module name sorts first comes first, whatever the order
    /// of the list: a module's imports still come before it, so `m`, free, comes before `a`, which waits for `z`.
    @Test
    void amongTheSourcesFreeToComeNextTheFirstByModuleNameComesFirst() {
        var sources = List.of(
                source("d", "import b;\nimport c;"),
                source("c", "print(3);"),
                source("b", "import a;"),
                source("a", "print(1);"));
        var waiting = List.of(source("z", "print(26);"), source("a", "import z;"), source("m", "print(13);"));

        for (var shift = 0; shift < sources.size(); shift++) {
            var shifted = new ArrayList<>(sources);
            Collections.rotate(shifted, shift);
            assertThat(engine.compileAll(shifted, vm.definitions()))
                    .extracting(CompiledModule::moduleName)
                    .containsExactly("a", "b", "c", "d");
            var reversed = new ArrayList<>(waiting.reversed());
            Collections.rotate(reversed, shift);
            assertThat(engine.compileAll(reversed, vm.definitions()))
                    .extracting(CompiledModule::moduleName)
                    .containsExactly("m", "z", "a");
        }
    }

    @Test
    void aSourceImportsAnInstalledModuleAndOneOfTheBatch() {
        vm.load(source("base", "export fn one() -> i32 { return 1; }"));

        var compiled = vm.loadAll(List.of(
                source("top", "import base;\nimport middle;\nprint(base.one() + middle.two());"),
                source("middle", "import base;\nexport fn two() -> i32 { return base.one() + 1; }")));

        assertThat(compiled).extracting(CompiledModule::moduleName).containsExactly("middle", "top");
        assertThat(printed).containsExactly("3");
        VmInvariants.check(vm);
    }

    @Test
    void twoModulesThatImportEachOtherAreAnErrorOnBothImports() {
        var failure = catchThrowableOfType(
                CompilationException.class,
                () -> engine.compileAll(
                        List.of(
                                source("a", "import b;\nexport fn f() -> i32 { return 1; }"),
                                source("b", "import a;\nexport fn g() -> i32 { return 2; }")),
                        vm.definitions()));

        var message = "modules 'a' and 'b' import each other: a imports b, b imports a; move what both need into "
                + "another module";
        assertThat(failure.diagnostics())
                .extracting(
                        d -> requireNonNull(d.location()).sourceName(),
                        d -> requireNonNull(d.location()).line(),
                        Diagnostic::code,
                        Diagnostic::message)
                .containsExactly(tuple("a.script", 1, "E0304", message), tuple("b.script", 1, "E0304", message));
        assertThat(failure).hasMessageStartingWith("compilation of 'a.script' and 'b.script' failed with 2 errors");
    }

    @Test
    void aCycleOfThreeModulesIsNamedFromItsModuleFirstByName() {
        var failure = catchThrowableOfType(
                CompilationException.class,
                () -> engine.compileAll(
                        List.of(
                                source("free", "export fn f() -> i32 { return 1; }"),
                                source("c", "import a;"),
                                source("a", "import free;\nimport b;"),
                                source("b", "import c;")),
                        vm.definitions()));

        var message = "modules 'a', 'b' and 'c' import each other: a imports b, b imports c, c imports a; move what "
                + "both need into another module";
        assertThat(failure.diagnostics())
                .extracting(
                        d -> requireNonNull(d.location()).sourceName(),
                        d -> requireNonNull(d.location()).line(),
                        Diagnostic::message)
                .containsExactly(
                        tuple("a.script", 2, message), tuple("b.script", 1, message), tuple("c.script", 1, message));
    }

    @Test
    void aCycleCompilesNothing() {
        var failure = catchThrowableOfType(
                CompilationException.class,
                () -> engine.compileAll(
                        List.of(
                                source("broken", "let x: i32 = \"no\";"),
                                source("a", "import b;"),
                                source("b", "import a;")),
                        vm.definitions()));

        assertThat(failure.diagnostics()).extracting(Diagnostic::code).containsExactly("E0304", "E0304");
    }

    @Test
    void theDiagnosticsOfSeveralSourcesComeInDependencyOrder() {
        var failure = catchThrowableOfType(
                CompilationException.class,
                () -> engine.compileAll(
                        List.of(
                                source("late", "import early;\nlet x: i32 = true;\nlet y: bool = 1;"),
                                source("early", "export fn f(x: i32) -> i32 {\n    let x = 2;\n    return x;\n}")),
                        vm.definitions()));

        assertThat(failure.diagnostics())
                .extracting(
                        d -> requireNonNull(d.location()).sourceName(),
                        d -> requireNonNull(d.location()).line())
                .containsExactly(tuple("early.script", 2), tuple("late.script", 2), tuple("late.script", 3));
        assertThat(failure.diagnostics().getFirst().code()).isEqualTo("W0001");
        assertThat(failure).hasMessageStartingWith("compilation of 'late.script' failed with 2 errors");
    }

    /// A source that imports a failing one, directly or not, is not compiled: its own error goes unreported.
    /// Every other source is compiled, so that its errors are reported too.
    @Test
    void sourcesThatDoNotImportAFailingOneAreStillCompiled() {
        var failure = catchThrowableOfType(
                CompilationException.class,
                () -> engine.compileAll(
                        List.of(
                                source("failing", "export fn f() -> i32 { return true; }"),
                                source("direct", "import failing;\nexport fn g() -> i32 { return \"x\"; }"),
                                source("indirect", "import direct;\nlet x: i32 = \"x\";"),
                                source("independent", "let y: i32 = \"y\";"),
                                source("fine", "print(1);")),
                        vm.definitions()));

        assertThat(failure.diagnostics())
                .extracting(d -> requireNonNull(d.location()).sourceName())
                .containsExactly("failing.script", "independent.script");
        assertThat(failure)
                .hasMessageStartingWith(
                        "compilation of 'failing.script' and 'independent.script' failed with 2 errors");
    }

    /// A module that imports itself is the first form of E0304, reported by its own compilation: the other
    /// sources of the batch compile.
    @Test
    void aSelfImportInABatchIsReportedByItsSource() {
        var failure = catchThrowableOfType(
                CompilationException.class,
                () -> engine.compileAll(
                        List.of(source("other", "let y: i32 = \"y\";"), source("selfish", "import selfish;")),
                        vm.definitions()));

        assertThat(failure.diagnostics())
                .extracting(Diagnostic::code, Diagnostic::message)
                .containsExactly(
                        tuple("E0210", "expected a value of type 'i32', found 'string'"),
                        tuple("E0304", "module 'selfish' imports itself"));
    }

    @Test
    void theWarningsOfACompiledBatchStayWithEachModule() {
        var compiled = engine.compileAll(
                List.of(source("b", "import a;\nprint(a.f());"), source("a", "export fn f() -> i32 { return 1; }")),
                vm.definitions());

        assertThat(compiled).extracting(CompiledModule::sourceName).containsExactly("a.script", "b.script");
        assertThat(compiled).allSatisfy(module -> assertThat(module.warnings()).isEmpty());
    }

    @Test
    void anEmptyBatchCompilesToNothing() {
        assertThat(engine.compileAll(List.of(), vm.definitions())).isEmpty();
        assertThat(vm.loadAll(List.of())).isEmpty();
    }

    @Test
    void twoSourcesOfOneModuleOrAnInstalledModuleAreRejected() {
        vm.load(source("taken", "print(1);"));

        assertThatThrownBy(() -> engine.compileAll(
                        List.of(
                                source("twice", "print(1);"),
                                Source.of("dir/other.script", "print(2);").withModuleName("twice")),
                        vm.definitions()))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("two sources of the batch are of module 'twice'");
        assertThatThrownBy(() -> vm.loadAll(List.of(source("taken", "print(2);"))))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("module 'taken' of the batch is already installed");
        assertThat(printed).containsExactly("1");
    }

    @Test
    @SuppressWarnings("NullAway")
    void theArgumentsAreChecked() {
        var other = Engine.create().newVm(printed::add);
        var sources = Arrays.asList(source("a", "print(1);"), null);

        assertThatThrownBy(() -> engine.compileAll(null, vm.definitions())).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> engine.compileAll(List.of(), null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> engine.compileAll(sources, vm.definitions())).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> vm.loadAll(null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> engine.compileAll(List.of(), other.definitions()))
                .isExactlyInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> engine.compileAll(List.of(Source.of("not-a-name.script", "")), vm.definitions()))
                .isExactlyInstanceOf(IllegalArgumentException.class);
    }

    /// `loadAll` stops at the first trap: the modules before it stay installed, it and those after it are not,
    /// and each can be loaded again.
    @Test
    void loadAllStopsAtTheFirstTrap() {
        var divisor = vm.defineVariable("divisor", ScriptType.I32, 0);
        var first = source("first", """
                export var count = 1;
                var kept: fn() -> i32 = fn() => 0;
                export fn keep(f: fn() -> i32) { kept = f; }
                export fn run() -> i32 { return kept(); }
                var list: List<i32> = [];
                export fn keepList(given: List<i32>) { list = given; }
                print("first");
                """);
        var second = source("second", """
                import first;
                export var held = [1, 2, 3];
                export fn total() -> i32 { return first.count + held.length - 2; }
                first.keep(total);
                first.keepList(held);
                print(10 / divisor);
                """);
        var third = source("third", "import second;\nprint(second.total());");

        var trap = catchThrowableOfType(ScriptTrap.class, () -> vm.loadAll(List.of(third, second, first)));

        // The first module stays installed; the second's cells are released, so that the list it gave away has one
        // holder, which VmInvariants checks, and the function it gave away is retired; the third is not installed.
        assertThat(trap.kind()).isEqualTo(TrapKind.INTEGER_DIVISION_BY_ZERO);
        assertThat(trap.moduleName()).isEqualTo("second");
        assertThat(printed).containsExactly("first");
        var retired = catchThrowableOfType(
                ScriptTrap.class,
                () -> vm.function("first", "run", IntSupplier.class).getAsInt());
        assertThat(retired.kind()).isEqualTo(TrapKind.FUNCTION_UNAVAILABLE);
        assertThat(retired.moduleName()).isEqualTo("second");
        assertThatThrownBy(() -> vm.function("second", "total", IntSupplier.class))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> vm.load(source("reader", "import third;")))
                .isInstanceOf(CompilationException.class)
                .hasMessageContaining("no module named 'third' is installed");
        VmInvariants.check(vm);
        divisor.setInt(5);
        vm.load(second);
        vm.load(third);
        assertThat(printed).containsExactly("first", "2", "2");
        VmInvariants.check(vm);
    }

    @Test
    void loadAllCompilesNothingAndInstallsNothingWhenASourceFails() {
        var failure = catchThrowableOfType(
                CompilationException.class,
                () -> vm.loadAll(List.of(source("good", "print(1);"), source("bad", "print(1 +);"))));

        assertThat(failure.diagnostics())
                .extracting(d -> requireNonNull(d.location()).sourceName())
                .containsOnly("bad.script");
        assertThat(printed).isEmpty();
        vm.load(source("good", "print(1);"));
        assertThat(printed).containsExactly("1");
    }

    @Test
    void aSourceThatUsesAPathAnotherSourcePublishesWithoutImportingItIsAnError() {
        var failure = catchThrowableOfType(
                CompilationException.class,
                () -> engine.compileAll(
                        List.of(
                                source("ui", "print(spawnWave(3));"),
                                source("waves", "export global fn spawnWave(n: i32) -> i32 { return n; }")),
                        vm.definitions()));

        assertThat(failure.diagnostics())
                .extracting(d -> requireNonNull(d.location()).sourceName(), Diagnostic::code, Diagnostic::message)
                .containsExactly(tuple(
                        "ui.script",
                        "E0310",
                        "'spawnWave' is published by module 'waves' of this batch; import 'waves' to use it"));
    }

    @Test
    void importingThePublishingSourceOrdersItFirstAndThePathResolves() {
        var compiled = vm.loadAll(List.of(
                source("ui", "import waves;\nprint(spawnWave(3));"),
                source("waves", "export global fn spawnWave(n: i32) -> i32 { return n * 2; }")));

        assertThat(compiled).extracting(CompiledModule::moduleName).containsExactly("waves", "ui");
        assertThat(printed).containsExactly("6");
        assertThat(vm.definingModule("spawnWave")).contains("waves");
        VmInvariants.check(vm);
    }

    private static Source source(String moduleName, String text) {
        return Source.of(moduleName + ".script", text);
    }
}
