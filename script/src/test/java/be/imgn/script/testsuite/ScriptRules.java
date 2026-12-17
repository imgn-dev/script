package be.imgn.script.testsuite;

import be.imgn.script.Diagnostic;
import be.imgn.script.testsuite.Expectation.ExpectedDiagnostic;
import be.imgn.script.testsuite.Expectation.ExpectedOutput;
import be.imgn.script.testsuite.Expectation.ExpectedTrap;
import be.imgn.script.testsuite.Expectation.ExpectedTrapFunction;
import be.imgn.script.testsuite.Expectation.ExpectedTrapOwner;
import java.util.HashSet;
import java.util.List;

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
        validateTrapOwner(script);
        validateTrapFunctions(script);
        if (script.expectations().stream()
                        .filter(Expectation.ExpectedFaults.class::isInstance)
                        .count()
                > 1) {
            throw new TestScriptException("a test can expect fault counts at most once");
        }
        if (script.expectations().stream()
                        .filter(Expectation.ExpectedCoroutines.class::isInstance)
                        .count()
                > 1) {
            throw new TestScriptException("a test can expect the live coroutines at most once");
        }
        validateInstallTraps(script);
        validateLoadTogether(script);
        validateOutputBeforeErrors(script);
        validateBatches(script);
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

    /// A file names at most one owner of its trap's budget, and only when it expects a trap.
    private static void validateTrapOwner(TestScript script) {
        var owners = script.expectations().stream()
                .filter(ExpectedTrapOwner.class::isInstance)
                .toList();
        if (owners.size() > 1) {
            throw new TestScriptException("a test can expect at most one trap owner");
        }
        if (!owners.isEmpty() && script.expectedTrap().isEmpty()) {
            throw new TestScriptException(
                    "line " + owners.getFirst().commentLine() + ": a trap owner needs an expected trap");
        }
    }

    /// A file names the function and the entry point of its trap at most once each, and only when it expects a
    /// trap.
    private static void validateTrapFunctions(TestScript script) {
        var functions = script.expectedTrapFunctions();
        var entryPoints =
                functions.stream().filter(ExpectedTrapFunction::entryPoint).count();
        if (entryPoints > 1 || functions.size() - entryPoints > 1) {
            throw new TestScriptException("a test can expect at most one trap function and one trap entry");
        }
        if (!functions.isEmpty() && script.expectedTrap().isEmpty()) {
            throw new TestScriptException(
                    "line " + functions.getFirst().commentLine() + ": a trap function needs an expected trap");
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

    /// A batch of reload or restore sections (milestone 7 design 16.6) runs its setup directives before it, so
    /// only its first section may have any, and a restore batch, which goes on in a new VM, no save and restore;
    /// the modules of a batch have distinct names; a file that loads its modules together has no batch; and
    /// `// setup: restore engine` is for a file with a restore section.
    private static void validateBatches(TestScript script) {
        var batches = script.batches();
        if (!batches.isEmpty() && script.loadTogether()) {
            throw new TestScriptException("a file that loads its modules together cannot reload or restore modules");
        }
        for (var batch : batches) {
            validateBatch(batch);
        }
        var restores = batches.stream().anyMatch(batch -> batch.getFirst().route() == TestScript.Route.RESTORE);
        if (!script.restoreEngine().isSame() && !restores) {
            throw new TestScriptException("a file with setup restore engine directives needs a restore section");
        }
    }

    private static void validateBatch(List<TestScript.BatchSection> batch) {
        var names = new HashSet<String>();
        for (var index = 0; index < batch.size(); index++) {
            var section = batch.get(index);
            var word = section.route().word();
            if (index > 0 && !section.setup().isEmpty()) {
                throw new TestScriptException(
                        "line " + section.setup().getFirst().line() + ": a setup directive "
                                + "comes before the first section of a " + word + " batch, not between its sections");
            }
            if (section.removed() && section.hasCode()) {
                throw new TestScriptException(
                        "line " + section.line() + ": a restore section that removes its module holds no code");
            }
            if (!names.add(section.moduleName())) {
                throw new TestScriptException("line " + section.line() + ": a second " + word + " section of module '"
                        + section.moduleName() + "' in one batch");
            }
        }
        var first = batch.getFirst();
        var saveAndRestore = first.setup().stream()
                .filter(SetupStep.SaveAndRestore.class::isInstance)
                .findFirst();
        if (first.route() == TestScript.Route.RESTORE && saveAndRestore.isPresent()) {
            throw new TestScriptException("line " + saveAndRestore.get().line()
                    + ": a restore batch cannot save and restore before it: it restores itself");
        }
        var errors = batch.stream().filter(section -> section.error() != null).count();
        if (errors > 1) {
            throw new TestScriptException("line " + batch.getLast().line() + ": a batch can expect at most one "
                    + first.route().word() + " error");
        }
    }
}
