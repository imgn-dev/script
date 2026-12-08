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
