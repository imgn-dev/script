package be.imgn.script.testsuite;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Diagnostic;
import be.imgn.script.Engine;
import be.imgn.script.ScriptTrap;
import be.imgn.script.Source;
import be.imgn.script.SourceLocation;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.compiler.Compiler;
import be.imgn.script.internal.vm.GlobalScope;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class OutcomeComparisonTest {

    @Test
    void matchingOutputHasNoMismatch() {
        var script = parse("print(1); // expect: 1\nprint(2); // expect: 2");

        assertThat(compare(script, new Outcome(List.of("1", "2"), List.of(), List.of(), null, List.of())))
                .isEmpty();
    }

    @Test
    void reportsDifferentMissingAndExtraOutputLines() {
        var script = parse("print(1); // expect: 1\nprint(2); // expect: 2");

        assertThat(compare(script, new Outcome(List.of("1", "3", "4"), List.of(), List.of(), null, List.of())))
                .containsExactly("output line 2: expected \"2\" but was \"3\"", "output line 3: unexpected \"4\"");
        assertThat(compare(script, new Outcome(List.of("1"), List.of(), List.of(), null, List.of())))
                .containsExactly("output line 2: expected \"2\" but nothing more was printed");
    }

    @Test
    void comparesDiagnosticsAsAMultiset() {
        var script = parse("x; // expect error E0201: unknown name 'x'\nx; // expect error E0201: unknown name 'x'");
        var once = List.of(error(1, 1, "E0201", "unknown name 'x'"));
        var twice = List.of(error(1, 1, "E0201", "unknown name 'x'"), error(2, 1, "E0201", "unknown name 'x'"));

        assertThat(compare(script, new Outcome(List.of(), twice, List.of(), null, List.of())))
                .isEmpty();
        assertThat(compare(script, new Outcome(List.of(), once, List.of(), null, List.of())))
                .containsExactly("missing error at line 2: E0201 unknown name 'x'");
    }

    @Test
    void reportsUnexpectedDiagnosticsAndWarnings() {
        var script = parse("print(1); // expect: 1");
        var warning = new Diagnostic(
                Diagnostic.Severity.WARNING,
                "W0001",
                "a warning",
                new SourceLocation("area/sample.script", 1, 3, 2, 2),
                "print(1);");

        assertThat(compare(script, new Outcome(List.of("1"), List.of(warning), List.of(), null, List.of())))
                .containsExactly("unexpected warning at 1:3: W0001 a warning");
    }

    @Test
    void anExplicitColumnMustMatch() {
        var script = parse("// expect error E0002 at 2:7: unterminated string literal");

        assertThat(compare(
                        script,
                        new Outcome(
                                List.of(),
                                List.of(error(2, 8, "E0002", "unterminated string literal")),
                                List.of(),
                                null,
                                List.of())))
                .containsExactly(
                        "missing error at 2:7: E0002 unterminated string literal",
                        "unexpected error at 2:8: E0002 unterminated string literal");
    }

    @Test
    void reportsAMissingTrap() {
        var script = parse("print(1 / 0); // expect trap: integer division by zero");

        assertThat(compare(script, new Outcome(List.of(), List.of(), List.of(), null, List.of())))
                .containsExactly("expected trap at line 1: integer division by zero, but the program did not trap");
    }

    @Test
    void reportsATrapWithTheWrongLineOrDescription() {
        var script = parse("print(1);\nprint(1 / 0); // expect trap: integer division by zero");
        var trapOnLineOne = trapAtLine(1);

        assertThat(compare(script, new Outcome(List.of(), List.of(), List.of(), trapOnLineOne, List.of())))
                .containsExactly("expected trap at line 2: integer division by zero, but it trapped at line 1: "
                        + "integer division by zero");
    }

    @Test
    void reportsATrapWhoseBudgetOwnerDiffers() {
        var script = parse("print(1 / 0); // expect trap: integer division by zero\n// expect trap owner: greedy");

        assertThat(compare(script, new Outcome(List.of(), List.of(), List.of(), trapAtLine(1), List.of())))
                .containsExactly("expected trap owner at line 2: greedy, but the trap names none");
    }

    @Test
    void reportsATrapWhoseEntryPointDiffers() {
        var script =
                parse("print(1 / 0); // expect trap: integer division by zero\n// expect trap entry: function a b");

        assertThat(compare(script, new Outcome(List.of(), List.of(), List.of(), trapAtLine(1), List.of())))
                .containsExactly("expected trap entry at line 2: function a b, but the trap names initializer sample"
                        + " <module initialiser>");
    }

    @Test
    void reportsAnUnexpectedTrap() {
        var script = parse("print(1); // expect: 1");

        assertThat(compare(script, new Outcome(List.of("1"), List.of(), List.of(), trapAtLine(1), List.of())))
                .containsExactly("unexpected trap at line 1: integer division by zero");
    }

    @Test
    void reportsClassProblemsFirst() {
        var script = parse("print(1); // expect: 1");

        assertThat(compare(
                        script,
                        new Outcome(
                                List.of("1"), List.of(), List.of(), null, List.of("script.sample leaves the sandbox"))))
                .containsExactly("script.sample leaves the sandbox");
    }

    /// Each batch's result is compared with the error the batch expects, by the line of its first section; a
    /// batch that expects an error must have run.
    @Test
    void comparesEachBatchWithTheErrorItExpects() {
        var script = parse("""
                // module: a
                print(1); // expect: 1
                // reload: a
                var x = 0;
                // snippet: i32
                1
                // reload: a
                // expect reload error: refused
                var x = 0;
                // snippet: i32
                2
                // restore: a
                // expect restore error: refused
                var x = 0;
                // snippet: i32
                3 // expect: 3""");
        var failed = new Outcome.BatchResult(3, "the save does not match");
        var succeeded = new Outcome.BatchResult(7, null);

        assertThat(compare(script, batchOutcome(failed, succeeded)))
                .containsExactly(
                        "the reload of line 3 failed: the save does not match",
                        "expected reload error at line 8: refused, but the reload succeeded",
                        "expected restore error at line 13: refused, but the restore did not run");
        assertThat(compare(
                        script,
                        batchOutcome(
                                new Outcome.BatchResult(3, null),
                                new Outcome.BatchResult(7, "other"),
                                new Outcome.BatchResult(12, "refused"))))
                .containsExactly("expected reload error at line 8: refused, but it failed with: other");
    }

    private static Outcome batchOutcome(Outcome.BatchResult... results) {
        return new Outcome(
                List.of("1", "3"),
                List.of(),
                List.of(),
                null,
                List.of(),
                List.of(),
                List.of(results),
                List.of(),
                Map.of(),
                0);
    }

    private static TestScript parse(String text) {
        return TestScriptParser.parse("area/sample.script", text);
    }

    private static List<String> compare(TestScript script, Outcome outcome) {
        return OutcomeComparison.mismatches(script, outcome);
    }

    /// Raises a real trap from a script whose division by zero is on `line`.
    private static ScriptTrap trapAtLine(int line) {
        var source = "\n".repeat(line - 1) + "print(1 / 0);";
        var compiled = Compiler.compile(Source.of("area/sample.script", source), "sample", GlobalScope.EMPTY);
        try {
            ApiAccess.factory().runtimeOf(Engine.create().newVm(text -> {})).install(compiled);
        } catch (ScriptTrap trap) {
            return trap;
        }
        throw new AssertionError("the script did not trap");
    }

    private static Diagnostic error(int line, int column, String code, String message) {
        return new Diagnostic(
                Diagnostic.Severity.ERROR,
                code,
                message,
                new SourceLocation("area/sample.script", line, column, 0, 0),
                "");
    }
}
