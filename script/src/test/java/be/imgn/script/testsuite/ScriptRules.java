package be.imgn.script.testsuite;

import be.imgn.script.Diagnostic;
import be.imgn.script.testsuite.Expectation.ExpectedDiagnostic;
import be.imgn.script.testsuite.Expectation.ExpectedOutput;
import be.imgn.script.testsuite.Expectation.ExpectedTrap;

/// The rules a test file's expectations must follow before it can be run (README, "Rules").
final class ScriptRules {

    private ScriptRules() {}

    static void validate(TestScript script) {
        if (script.expectations().isEmpty()) {
            throw new TestScriptException("test has no expectations");
        }
        var traps = script.expectations().stream()
                .filter(ExpectedTrap.class::isInstance)
                .count();
        if (traps > 1) {
            throw new TestScriptException("a test can expect at most one trap");
        }
        script.expectedTrap().ifPresent(trap -> validateTrap(script, trap));
        validateInstallTraps(script);
        validateLoadTogether(script);
        validateOutputBeforeErrors(script);
    }

    private static void validateTrap(TestScript script, ExpectedTrap trap) {
        var expectsErrors = script.expectedDiagnostics().stream()
                .anyMatch(diagnostic -> diagnostic.severity() == Diagnostic.Severity.ERROR);
        if (expectsErrors) {
            throw new TestScriptException("a test that expects compile errors cannot expect a trap");
        }
        var outputAfterTrap =
                script.expectedOutput().stream().anyMatch(output -> output.commentLine() > trap.commentLine());
        if (outputAfterTrap) {
            throw new TestScriptException(
                    "nothing can be printed after the expected trap on line " + trap.commentLine());
        }
    }

    /// An install trap ends no run, so output may follow it, but the file's one `expect trap` comes after every install
    /// trap, and compile errors stop the run before any installation (milestone 6 plan, refinement 3).
    private static void validateInstallTraps(TestScript script) {
        var installTraps = script.expectedInstallTraps();
        if (installTraps.isEmpty()) {
            return;
        }
        var expectsErrors = script.expectedDiagnostics().stream()
                .anyMatch(diagnostic -> diagnostic.severity() == Diagnostic.Severity.ERROR);
        if (expectsErrors) {
            throw new TestScriptException("a test that expects compile errors cannot expect an install trap");
        }
        var trap = script.expectedTrap().orElse(null);
        var last = installTraps.getLast();
        if (trap != null && trap.commentLine() < last.commentLine()) {
            throw new TestScriptException("line " + trap.commentLine() + ": the expected trap must come after "
                    + "every expected install trap, the last on line " + last.commentLine());
        }
    }

    /// A batch has at least two modules (milestone 6 design 13), and no save and restore comes between them.
    private static void validateLoadTogether(TestScript script) {
        var modules = script.sections().stream()
                .filter(TestScript.ModuleSection.class::isInstance)
                .count();
        if (script.loadTogether() && modules < 2) {
            throw new TestScriptException("a file that loads its modules together needs at least two module sections");
        }
        var restore = script.sections().stream()
                .flatMap(section -> section.setup().stream())
                .filter(SetupStep.SaveAndRestore.class::isInstance)
                .findFirst();
        if (script.loadTogether() && restore.isPresent()) {
            throw new TestScriptException("line " + restore.get().line()
                    + ": a file that loads its modules together cannot save and restore between them");
        }
    }

    /// Output can only come from modules before the first error, so `expect:` must come before it.
    private static void validateOutputBeforeErrors(TestScript script) {
        var firstErrorLine = script.expectedDiagnostics().stream()
                .filter(diagnostic -> diagnostic.severity() == Diagnostic.Severity.ERROR)
                .mapToInt(ExpectedDiagnostic::line)
                .min();
        if (firstErrorLine.isEmpty()) {
            return;
        }
        for (ExpectedOutput output : script.expectedOutput()) {
            if (output.commentLine() >= firstErrorLine.getAsInt()) {
                throw new TestScriptException("line " + output.commentLine() + ": no output can be expected at or "
                        + "after the first expected error, on line " + firstErrorLine.getAsInt());
            }
        }
    }
}
