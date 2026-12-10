package be.imgn.script.testsuite;

import be.imgn.script.internal.semantics.ExpectedResult;
import be.imgn.script.testsuite.Expectation.ExpectedDiagnostic;
import be.imgn.script.testsuite.Expectation.ExpectedOutput;
import be.imgn.script.testsuite.Expectation.ExpectedTrap;
import java.util.List;
import java.util.Optional;

/// A parsed test file: the class directives of its engine, its module and snippet sections, each with the setup
/// steps performed before it, and its expectations.
///
/// @param sourceName the file's path relative to the suite root, used as the source name of every section
/// @param classDirectives the `// setup: class` directives, in file order; when there are any, the file runs on an
///     engine of its own
/// @param structDirectives the `// setup: struct` and `// setup: record` directives, in file order; when there are
///     any, the file runs on an engine of its own
/// @param sections the modules to load and the snippets to evaluate, in order
/// @param expectations every expectation, in file order
record TestScript(
        String sourceName,
        List<ClassDirective> classDirectives,
        List<StructDirective> structDirectives,
        List<Section> sections,
        List<Expectation> expectations) {

    TestScript {
        classDirectives = List.copyOf(classDirectives);
        structDirectives = List.copyOf(structDirectives);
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

    /// One section of a test file: a module to load, or a snippet to evaluate.
    sealed interface Section {

        /// Returns the file's text with every line outside the section blanked, so that line numbers in diagnostics
        /// and stack traces are the file's.
        String text();

        /// Returns the setup steps the host performs before the section, in file order.
        List<SetupStep> setup();
    }

    /// One module of a test file.
    ///
    /// @param moduleName the module's name
    /// @param text the file's text with every line outside the section blanked
    /// @param setup the setup steps the host performs before loading the module, in file order
    record ModuleSection(String moduleName, String text, List<SetupStep> setup) implements Section {

        ModuleSection {
            setup = List.copyOf(setup);
        }
    }

    /// One snippet of a test file (milestone 2 design 12.2), evaluated in the VM after the sections before it.
    ///
    /// @param expected the result the snippet must produce, from its `// snippet: TYPE` line
    /// @param text the file's text with every line outside the section blanked
    /// @param setup the setup steps the host performs before evaluating the snippet, in file order
    record SnippetSection(ExpectedResult expected, String text, List<SetupStep> setup) implements Section {

        SnippetSection {
            setup = List.copyOf(setup);
        }
    }
}
