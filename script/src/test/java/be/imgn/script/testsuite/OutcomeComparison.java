package be.imgn.script.testsuite;

import static java.util.Objects.requireNonNull;

import be.imgn.script.Diagnostic;
import be.imgn.script.ScriptFunction;
import be.imgn.script.ScriptTrap;
import be.imgn.script.testsuite.Expectation.ExpectedDiagnostic;
import be.imgn.script.testsuite.Expectation.ExpectedTrap;
import be.imgn.script.testsuite.Expectation.ExpectedTrapFunction;
import be.imgn.script.testsuite.Expectation.ExpectedTrapOwner;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/// Compares what a test file expects with what happened, as a list of readable mismatches (empty when they agree).
final class OutcomeComparison {

    private OutcomeComparison() {}

    static List<String> mismatches(TestScript script, Outcome outcome) {
        var mismatches = new ArrayList<String>(outcome.classProblems());
        mismatches.addAll(outcome.roundTripProblems());
        compareOutput(script, outcome, mismatches);
        compareDiagnostics(script.expectedDiagnostics(), outcome.diagnostics(), mismatches);
        compareInstallTraps(script, outcome, mismatches);
        compareBatches(script, outcome, mismatches);
        compareTrap(script.expectedTrap().orElse(null), outcome.trap(), mismatches);
        compareTrapOwner(script.expectedTrapOwner().orElse(null), outcome.trap(), mismatches);
        compareTrapFunctions(script.expectedTrapFunctions(), outcome.trap(), mismatches);
        compareFaults(script.expectedFaults().orElse(null), outcome.faultCounts(), mismatches);
        compareCoroutines(script.expectedCoroutines().orElse(null), outcome.liveCoroutines(), mismatches);
        return mismatches;
    }

    private static void compareOutput(TestScript script, Outcome outcome, List<String> mismatches) {
        var expected = script.expectedOutput().stream()
                .map(Expectation.ExpectedOutput::text)
                .toList();
        var actual = outcome.output();
        var commonLength = Math.min(expected.size(), actual.size());
        for (var index = 0; index < commonLength; index++) {
            if (!expected.get(index).equals(actual.get(index))) {
                mismatches.add(String.format(
                        Locale.ROOT,
                        "output line %d: expected \"%s\" but was \"%s\"",
                        index + 1,
                        expected.get(index),
                        actual.get(index)));
            }
        }
        for (var index = commonLength; index < expected.size(); index++) {
            mismatches.add("output line " + (index + 1) + ": expected \"" + expected.get(index) + "\" but nothing "
                    + "more was printed");
        }
        for (var index = commonLength; index < actual.size(); index++) {
            mismatches.add("output line " + (index + 1) + ": unexpected \"" + actual.get(index) + "\"");
        }
    }

    /// Diagnostics are compared as a multiset: each expected one consumes one matching actual diagnostic.
    private static void compareDiagnostics(
            List<ExpectedDiagnostic> expected, List<Diagnostic> actual, List<String> mismatches) {
        var unmatched = new ArrayList<>(actual);
        for (var expectation : expected) {
            var match = unmatched.stream().filter(expectation::matches).findFirst();
            if (match.isPresent()) {
                unmatched.remove(match.get());
            } else {
                mismatches.add("missing " + expectation.describe());
            }
        }
        for (var diagnostic : unmatched) {
            var location = requireNonNull(diagnostic.location());
            mismatches.add("unexpected " + diagnostic.severity().label() + " at " + location.line() + ":"
                    + location.column() + ": " + diagnostic.code() + " " + diagnostic.message());
        }
    }

    private static void compareTrap(
            @Nullable ExpectedTrap expectedTrap, @Nullable ScriptTrap actual, List<String> mismatches) {
        if (expectedTrap == null) {
            if (actual != null) {
                mismatches.add("unexpected trap at line " + trapLine(actual) + ": " + actual.getMessage());
            }
            return;
        }
        if (actual == null) {
            mismatches.add("expected trap at line " + expectedTrap.commentLine() + ": " + expectedTrap.description()
                    + ", but the program did not trap");
        } else if (!expectedTrap.description().equals(actual.getMessage())
                || expectedTrap.commentLine() != trapLine(actual)) {
            mismatches.add("expected trap at line " + expectedTrap.commentLine() + ": " + expectedTrap.description()
                    + ", but it trapped at line " + trapLine(actual) + ": " + actual.getMessage());
        }
    }

    /// Compares the owner of the budget a trap names (`budgetOwner()`) with the one the file expects, if any.
    private static void compareTrapOwner(
            @Nullable ExpectedTrapOwner expected, @Nullable ScriptTrap actual, List<String> mismatches) {
        if (expected == null || actual == null) {
            return;
        }
        var owner = actual.budgetOwner().orElse("none");
        if (!owner.equals(expected.owner())) {
            mismatches.add("expected trap owner at line " + expected.commentLine() + ": " + expected.owner()
                    + ", but the trap names " + owner);
        }
    }

    /// Compares the function at fault and the entry point a trap names (`function()`, `entryPoint()`) with those
    /// the file expects.
    private static void compareTrapFunctions(
            List<ExpectedTrapFunction> expected, @Nullable ScriptTrap actual, List<String> mismatches) {
        if (actual == null) {
            return;
        }
        for (var function : expected) {
            var named = (function.entryPoint() ? actual.entryPoint() : actual.function())
                    .map(OutcomeComparison::describe)
                    .orElse("none");
            if (!named.equals(function.function())) {
                mismatches.add("expected trap " + (function.entryPoint() ? "entry" : "function") + " at line "
                        + function.commentLine() + ": " + function.function() + ", but the trap names " + named);
            }
        }
    }

    /// Describes `function` as a test file's comment names it: its kind in lower case, its module and its name.
    private static String describe(ScriptFunction function) {
        return function.kind().name().toLowerCase(Locale.ROOT) + " " + function.moduleName() + " " + function.name();
    }

    /// Compares the fault counts the file expects at its end with the modules' counts (milestone 8 design 16.1).
    private static void compareFaults(
            Expectation.@Nullable ExpectedFaults expected, Map<String, Long> actual, List<String> mismatches) {
        if (expected == null) {
            return;
        }
        expected.counts().forEach((module, count) -> {
            var found = actual.get(module);
            if (!count.equals(found)) {
                mismatches.add("expected faults at line " + expected.commentLine() + ": " + module + "=" + count
                        + ", but " + (found == null ? "it is not installed" : "its count is " + found));
            }
        });
    }

    /// Compares the live coroutines the file expects at its end with the VM's (milestone 10).
    private static void compareCoroutines(
            Expectation.@Nullable ExpectedCoroutines expected, int actual, List<String> mismatches) {
        if (expected != null && expected.count() != actual) {
            mismatches.add("expected coroutines at line " + expected.commentLine() + ": " + expected.count() + ", but "
                    + actual + " live");
        }
    }

    /// Compares the install trap each module section expects with the trap its installation raised, by module.
    private static void compareInstallTraps(TestScript script, Outcome outcome, List<String> mismatches) {
        for (var section : script.sections()) {
            if (!(section instanceof TestScript.ModuleSection module) || module.installTrap() == null) {
                continue;
            }
            var expected = module.installTrap();
            var actual = outcome.installTraps().stream()
                    .filter(installTrap -> installTrap.moduleName().equals(module.moduleName()))
                    .map(Outcome.InstallTrap::trap)
                    .findFirst()
                    .orElse(null);
            if (actual == null) {
                mismatches.add("expected install trap at line " + expected.commentLine() + ": " + expected.description()
                        + ", but module '" + module.moduleName() + "' did not trap");
            } else if (!expected.description().equals(actual.getMessage())
                    || expected.commentLine() != trapLine(actual)) {
                mismatches.add("expected install trap at line " + expected.commentLine() + ": "
                        + expected.description() + ", but it trapped at line " + trapLine(actual) + ": "
                        + actual.getMessage());
            }
        }
    }

    /// Compares each batch's result with the error it expects, if any; a batch that expects an error must have
    /// run.
    private static void compareBatches(TestScript script, Outcome outcome, List<String> mismatches) {
        for (var batch : script.batches()) {
            var word = batch.getFirst().route().word();
            var expected = batch.stream()
                    .map(TestScript.BatchSection::error)
                    .filter(Objects::nonNull)
                    .findFirst()
                    .orElse(null);
            var result = outcome.batches().stream()
                    .filter(candidate -> candidate.line() == batch.getFirst().line())
                    .findFirst()
                    .orElse(null);
            if (result == null) {
                if (expected != null) {
                    mismatches.add("expected " + word + " error at line " + expected.commentLine() + ": "
                            + expected.message() + ", but the " + word + " did not run");
                }
                continue;
            }
            var actual = result.failure();
            if (expected == null && actual != null) {
                mismatches.add("the " + word + " of line " + result.line() + " failed: " + actual);
            } else if (expected != null && actual == null) {
                mismatches.add("expected " + word + " error at line " + expected.commentLine() + ": "
                        + expected.message() + ", but the " + word + " succeeded");
            } else if (expected != null && !expected.message().equals(actual)) {
                mismatches.add("expected " + word + " error at line " + expected.commentLine() + ": "
                        + expected.message() + ", but it failed with: " + actual);
            }
        }
    }

    private static int trapLine(ScriptTrap trap) {
        return trap.scriptStackTrace().isEmpty()
                ? 0
                : trap.scriptStackTrace().getFirst().line();
    }
}
