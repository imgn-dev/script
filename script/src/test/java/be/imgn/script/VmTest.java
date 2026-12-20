package be.imgn.script;

import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.assertj.core.api.Assertions.tuple;

import be.imgn.script.internal.compiler.Compiler;
import be.imgn.script.internal.vm.GlobalScope;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntUnaryOperator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.EnumSource;

@ParameterizedClass
@EnumSource(Metering.class)
class VmTest {

    private final Metering metering;

    private final List<String> printed = new ArrayList<>();
    private final Engine engine;
    private final Vm vm;

    VmTest(Metering metering) {
        this.metering = metering;
        engine = metering.builder().build();
        vm = engine.newVm(printed::add);
    }

    @Test
    void loadingAModuleRunsItsStatementsAndPrintsThroughTheSink() {
        vm.load(Source.of("hello.script", "print(\"Hello\");\nprint(1 + 2);\nprint(0.5);\nprint(1 < 2);"));

        assertThat(printed).containsExactly("Hello", "3", "0.5", "true");
    }

    @Test
    void printingAStringWithLineBreaksIsOneCallOfTheSink() {
        vm.load(Source.of("lines.script", "print(\"a\\nb\");"));

        assertThat(printed).containsExactly("a\nb");
    }

    @Test
    void eachVmPrintsToItsOwnSink() {
        var firstOutput = new ArrayList<String>();
        var secondOutput = new ArrayList<String>();
        var source = Source.of("shared.script", "print(\"ran\");");

        engine.newVm(firstOutput::add).load(source);
        engine.newVm(secondOutput::add).load(source);

        assertThat(firstOutput).containsExactly("ran");
        assertThat(secondOutput).containsExactly("ran");
    }

    @Test
    void aCompilationExceptionCarriesEveryDiagnosticInSourceOrder() {
        var exception = catchThrowableOfType(
                CompilationException.class,
                () -> vm.load(Source.of("broken.script", "print(1 + true);\nprint(x);\nprint(1)")));

        assertThat(exception.diagnostics()).extracting(Diagnostic::code).containsExactly("E0202", "E0201", "E0102");
        assertThat(exception.getMessage()).isEqualTo("""
                        compilation of 'broken.script' failed with 3 errors
                        broken.script:1:7: error E0202: operator '+' cannot be applied to 'i32' and 'bool'
                        broken.script:2:7: error E0201: unknown name 'x'
                        broken.script:3:9: error E0102: expected ';', found end of file""");
        assertThat(printed).isEmpty();
    }

    @Test
    void loadingReturnsTheCompiledModuleWithItsWarningsInSourceOrder() {
        // The checker binds the block before declaring the variable, so it reports W0002 (line 4) before W0001
        // (line 2).
        var text = """
                fn f(x: i32) {
                    let x = {
                        while true { }
                        1
                    };
                }
                print("loaded");
                """;
        var reported = Compiler.compile(Source.of("warnings.script", text), "warnings", GlobalScope.EMPTY)
                .diagnostics();
        assertThat(reported).extracting(Diagnostic::code).containsExactly("W0002", "W0001");

        var module = vm.load(Source.of("scripts/warnings.script", text));

        assertThat(module.moduleName()).isEqualTo("scripts.warnings");
        assertThat(module.sourceName()).isEqualTo("scripts/warnings.script");
        assertThat(module.warnings()).extracting(Diagnostic::code).containsExactly("W0001", "W0002");
        assertThat(module.warnings())
                .extracting(diagnostic -> requireNonNull(diagnostic.location()).line())
                .containsExactly(2, 4);
        assertThatThrownBy(() -> module.warnings().clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThat(printed).containsExactly("loaded");
    }

    @Test
    void aModuleWithoutWarningsHasNone() {
        assertThat(vm.load(Source.of("clean.script", "print(1);")).warnings()).isEmpty();
    }

    @Test
    void installingRunsACompiledModule() {
        var module = engine.compile(Source.of("compiled.script", "print(\"installed\");"), vm.definitions());
        assertThat(printed).isEmpty();

        vm.install(module);

        assertThat(printed).containsExactly("installed");
    }

    /// Every kind of export behaves in its own module as without `export`, and the host calls exported
    /// functions as before: through scalars, never through a script struct or sum type, exported or not
    /// (milestone 6 design 6.1).
    @Test
    void theHostCallsExportedFunctionsOfAModuleThatExportsEveryKindOfDeclaration() {
        vm.load(Source.of("game.script", """
                export struct Hit { damage: i32 }
                export enum Outcome { Struck(Hit), Missed }
                export const bonus = 2;
                export let base = 10;
                export var total = 0;
                export fn score(hits: i32) -> i32 {
                    total += hits * bonus;
                    return base + total;
                }
                export fn hit(damage: i32) -> Hit { return Hit { damage: damage }; }
                export fn judge(damage: i32) -> Outcome {
                    return if damage > 0 { Outcome.Struck(hit(damage)) } else { Outcome.Missed };
                }
                print(score(1));
                """));

        var score = vm.function("game", "score", IntUnaryOperator.class);

        assertThat(printed).containsExactly("12");
        assertThat(score.applyAsInt(3)).isEqualTo(18);
        assertThat(vm.call("game", "score", 1)).isEqualTo(20);
        assertThatThrownBy(() -> vm.function("game", "hit", IntUnaryOperator.class))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("function 'hit' cannot be called from the host: its type 'Hit' has no record; call it with "
                        + "Vm.console(), or see the VM's state with Vm.inspect()");
        assertThatThrownBy(() -> vm.function("game", "judge", IntUnaryOperator.class))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("function 'judge' cannot be called from the host: its type 'Outcome' cannot cross to the"
                        + " host; call it with Vm.console(), or see the VM's state with Vm.inspect()");
    }

    @Test
    void aModuleNameCannotBeInstalledTwice() {
        var module = engine.compile(Source.of("twice.script", "print(1);"), vm.definitions());
        vm.install(module);

        assertThatThrownBy(() -> vm.install(module))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("a module named 'twice' is already loaded");
        assertThatThrownBy(() -> vm.load(Source.of("twice.script", "print(2);")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("a module named 'twice' is already loaded");
        assertThat(printed).containsExactly("1");
    }

    @Test
    void aTrapNamesItsKindModuleAndLine() {
        var trap = catchThrowableOfType(
                ScriptTrap.class, () -> vm.load(Source.of("scripts/combat.script", "print(1);\nprint(10 / 0);")));

        assertThat(trap.kind()).isEqualTo(TrapKind.INTEGER_DIVISION_BY_ZERO);
        assertThat(trap.getMessage()).isEqualTo("integer division by zero");
        assertThat(trap.moduleName()).isEqualTo("scripts.combat");
        assertThat(trap.scriptStackTrace())
                .map(ScriptStackFrame::toString)
                .containsExactly("<module initialiser> (scripts/combat.script:2:10)");
        assertThat(trap.location()).contains(new SourceLocation("scripts/combat.script", 2, 10, 19, 20));
        assertThat(printed).containsExactly("1");
    }

    @Test
    void aTrapsScriptStackRunsThroughTheFunctionsThatLedToIt() {
        var source = """
                fn a(x: i32) -> i32 { return b(x) + 1; }
                fn b(x: i32) -> i32 {
                    return c(x - 1);
                }
                fn c(x: i32) -> i32 { return 10 / x; }
                print(a(1));
                """;

        var trap = catchThrowableOfType(ScriptTrap.class, () -> vm.load(Source.of("calls.script", source)));

        assertThat(trap.scriptStackTrace())
                .map(ScriptStackFrame::toString)
                .containsExactly(
                        "c (calls.script:5:33)",
                        "b (calls.script:3:12)",
                        "a (calls.script:1:30)",
                        "<module initialiser> (calls.script:6:7)");
    }

    @Test
    void runawayRecursionTrapsWithTheStackOverflowAsItsCause() {
        var source = "fn down(n: i32) -> i32 { return down(n + 1) + 1; }\nprint(down(0));";

        var trap = catchThrowableOfType(ScriptTrap.class, () -> vm.load(Source.of("deep.script", source)));

        assertThat(trap.kind()).isEqualTo(TrapKind.CALL_DEPTH_EXCEEDED);
        assertThat(trap.moduleName()).isEqualTo("deep");
        // Each frame stands at the recursive call, found by its line in a stack overflow's frames (design 5.6).
        assertThat(trap.scriptStackTrace()).first().hasToString("down (deep.script:1:33)");
        assertThat(trap.diagnostic("DEEP01"))
                .map(Diagnostic::sourceLine)
                .contains(source.lines().findFirst().orElseThrow());
        if (metering == Metering.METERED) {
            // A metered engine counts the depth, and traps before the stack overflows (milestone 8 design 5).
            assertThat(trap.getMessage()).isEqualTo("call depth exceeded (limit 4096 units)");
            assertThat(trap.getCause()).isNull();
        } else {
            assertThat(trap.getMessage()).isEqualTo("call depth exceeded");
            assertThat(trap.getCause()).isInstanceOf(StackOverflowError.class);
            // Its Java stack trace is the overflow's, which holds the script frames.
            assertThat(trap.getStackTrace())
                    .isEqualTo(requireNonNull(trap.getCause()).getStackTrace());
        }
        // The VM stays usable.
        vm.load(Source.of("after.script", "print(1);"));
        assertThat(printed).containsExactly("1");
    }

    @Test
    void theJavaStackTraceShowsTheScriptLine() {
        var trap = catchThrowableOfType(ScriptTrap.class, () -> vm.load(Source.of("stack.script", "print(1 % 0);")));

        assertThat(trap.getStackTrace()).anySatisfy(element -> {
            assertThat(element.getClassLoaderName()).isEqualTo("script:stack");
            assertThat(element.getFileName()).isEqualTo("stack.script");
            assertThat(element.getLineNumber()).isEqualTo(1);
        });
    }

    /// A module is named after the whole path of its source, `/` and `\` alike, so that two files of the same name
    /// in two folders are two modules.
    @Test
    void moduleNamesComeFromTheSourcePath() {
        vm.load(Source.of("scripts/combat.script", "print(1);"));
        vm.load(Source.of("other/combat.script", "print(2);"));

        assertThatThrownBy(() -> vm.load(Source.of("scripts\\combat.script", "print(3);")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("a module named 'scripts.combat' is already loaded");
        assertThat(printed).containsExactly("1", "2");
        assertThat(vm.inspect().modules())
                .extracting(Inspection.Module::name, Inspection.Module::sourceName)
                .containsExactly(
                        tuple("scripts.combat", "scripts/combat.script"), tuple("other.combat", "other/combat.script"));
    }

    @Test
    void invalidModuleNamesAreRejected() {
        var sourceNames = List.of(
                "2fast.script",
                "match.script",
                "a-b.script",
                "_.script",
                "",
                "./a.script",
                "/home/a.script",
                "\\a.script",
                "C:\\scripts\\a.script",
                "a/../b.script",
                "a//b.script",
                "a/.script",
                "my-folder/a.script",
                "a.b.script");
        for (var sourceName : sourceNames) {
            assertThatThrownBy(() -> vm.load(Source.of(sourceName, "print(1);")))
                    .as(sourceName)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageStartingWith("source '" + sourceName + "' gives no module name: ")
                    .hasMessageEndingWith("; give the source a module name with Source.withModuleName");
        }
        assertThat(vm.inspect().modules()).isEmpty();
    }

    @Test
    void aModuleThatTrappedIsNotInstalledAndCanBeLoadedAgain() {
        assertThatThrownBy(() -> vm.load(Source.of("retry.script", "print(1 / 0);")))
                .isInstanceOf(ScriptTrap.class);

        vm.load(Source.of("retry.script", "print(\"second attempt\");"));

        assertThat(printed).containsExactly("second attempt");
    }

    @Test
    void aTrapInAModuleVariablesInitializerIsInTheModuleInitializer() {
        var trap = catchThrowableOfType(
                ScriptTrap.class,
                () -> vm.load(Source.of("ratio.script", "var divisor = 0;\nvar ratio =\n    10 / divisor;")));

        assertThat(trap.scriptStackTrace())
                .map(ScriptStackFrame::toString)
                .containsExactly("<module initialiser> (ratio.script:3:8)", "<module initialiser> (ratio.script:2:1)");
    }

    /// Each installation creates the module's cells: after a trap in its initialiser, loading the module again starts
    /// from the initial values, not from what the failed initialiser stored.
    @Test
    void aModuleThatTrappedInItsInitializerLeavesNoStateBehind() {
        var source = Source.of("counter.script", """
                var count = 0;
                fn next() -> i32 { count += 1; return count; }
                print(next());
                print(10 / (next() - 2));
                """);

        assertThatThrownBy(() -> vm.load(source)).isInstanceOf(ScriptTrap.class);
        assertThatThrownBy(() -> vm.load(source)).isInstanceOf(ScriptTrap.class);
        vm.load(Source.of("counter.script", "var count = 5;\nprint(count);"));

        assertThat(printed).containsExactly("1", "1", "5");
    }

    @Test
    void aModuleInstalledInTwoVmsHasCellsInEach() {
        var module = engine.compile(
                Source.of("shared.script", "var runs = 0;\nfn run() { runs += 1; print(runs); }\nrun();\nrun();"),
                vm.definitions());
        var otherOutput = new ArrayList<String>();

        vm.install(module);
        engine.newVm(otherOutput::add).install(module);

        assertThat(printed).containsExactly("1", "2");
        assertThat(otherOutput).containsExactly("1", "2");
    }

    @Test
    void aModuleThatFailedToCompileCanBeLoadedAgain() {
        assertThatThrownBy(() -> vm.load(Source.of("retry.script", "print(;")))
                .isInstanceOf(CompilationException.class);

        vm.load(Source.of("retry.script", "print(\"fixed\");"));

        assertThat(printed).containsExactly("fixed");
    }

    // Passing null on purpose, to check that the public API rejects it.
    @SuppressWarnings("NullAway")
    @Test
    void argumentsAreChecked() {
        assertThatThrownBy(() -> vm.load(null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> metering.builder().build().newVm(null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> Source.of(null, "")).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> Source.of("a", null)).isInstanceOf(NullPointerException.class);
    }
}
