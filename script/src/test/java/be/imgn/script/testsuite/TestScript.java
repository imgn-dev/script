package be.imgn.script.testsuite;

import be.imgn.script.testsuite.Expectation.ExpectedDiagnostic;
import be.imgn.script.testsuite.Expectation.ExpectedOutput;
import be.imgn.script.testsuite.Expectation.ExpectedTrap;
import java.util.List;
import java.util.Optional;

/// A parsed test file: its module sections and its expectations.
///
/// @param sourceName the file's path relative to the suite root, used as the source name of every section
/// @param sections the modules to load, in order
/// @param expectations every expectation, in file order
record TestScript(String sourceName, List<ModuleSection> sections, List<Expectation> expectations) {

    TestScript {
        sections = List.copyOf(sections);
        expectations = List.copyOf(expectations);
    }

    List<ExpectedOutput> expectedOutput() {
        return expectations.stream()
                .filter(ExpectedOutput.class::isInstance)
                .map(ExpectedOutput.class::cast)
                .toList();
    }

    List<ExpectedDiagnostic> expectedDiagnostics() {
        return expectations.stream()
                .filter(ExpectedDiagnostic.class::isInstance)
                .map(ExpectedDiagnostic.class::cast)
                .toList();
    }

    Optional<ExpectedTrap> expectedTrap() {
        return expectations.stream()
                .filter(ExpectedTrap.class::isInstance)
                .map(ExpectedTrap.class::cast)
                .findFirst();
    }

    /// One module of a test file.
    ///
    /// @param moduleName the module's name
    /// @param text the file's text with every line outside the section blanked, so that line numbers in diagnostics
    ///     and stack traces are the file's
    record ModuleSection(String moduleName, String text) {}
}
