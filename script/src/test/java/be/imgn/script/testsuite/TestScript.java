package be.imgn.script.testsuite;

import static java.util.Objects.requireNonNull;

import be.imgn.script.ScriptType;
import be.imgn.script.internal.java.JavaClasses;
import be.imgn.script.internal.runtime.HostTypes;
import be.imgn.script.internal.semantics.ExpectedResult;
import be.imgn.script.testsuite.Expectation.ExpectedBatchError;
import be.imgn.script.testsuite.Expectation.ExpectedDiagnostic;
import be.imgn.script.testsuite.Expectation.ExpectedInstallTrap;
import be.imgn.script.testsuite.Expectation.ExpectedOutput;
import be.imgn.script.testsuite.Expectation.ExpectedTrap;
import be.imgn.script.testsuite.Expectation.ExpectedTrapOwner;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/// A parsed test file: the class directives of its engine, its module and snippet sections, each with the setup
/// steps performed before it, and its expectations.
///
/// @param sourceName the file's path relative to the suite root, used as the source name of every section
/// @param classDirectives the `// setup: class` directives, in file order; when there are any, the file runs on
/// an
///     engine of its own
/// @param structDirectives the `// setup: struct` and `// setup: record` directives, in file order; when there
/// are
///     any, the file runs on an engine of its own
/// @param loadTogether whether the file has the directive `// setup: load together`: its module sections load
///     as one batch, in dependency order (milestone 6 design 6.4, 13)
/// @param metered whether the file runs on a metered engine (milestone 8 plan, step 1): it has the directive
///     `// setup: metered`, or a `// setup: limits` directive
/// @param transactional whether each snippet section runs in its own transaction (milestone 8 design 16.1): the
///     file has the directive `// setup: transactional`
/// @param noRoundTrip why the file's end state cannot be saved, from `// setup: no round trip: REASON`, or
///     `null`: the host then saves the VM at the end of the run, restores it into a new VM and checks that it
///     saves the same bytes (milestone 7 plan, refinement 10)
/// @param engineOptions the options of the file's engine that its `// setup: engine` directives change; when they
///     are not the default ones, the file runs on an engine of its own
/// @param restoreEngine how the engine of the file's restores of changed code differs from the file's own,
///     from its `// setup: restore engine` directives
/// @param sections the modules to load, the snippets to evaluate and the modules to reload or restore, in order
/// @param expectations every expectation, in file order
record TestScript(
        String sourceName,
        List<ClassDirective> classDirectives,
        List<StructDirective> structDirectives,
        boolean loadTogether,
        boolean metered,
        boolean transactional,
        @Nullable String noRoundTrip,
        EngineOptions engineOptions,
        RestoreEngine restoreEngine,
        List<Section> sections,
        List<Expectation> expectations) {

    TestScript {
        classDirectives = List.copyOf(classDirectives);
        structDirectives = List.copyOf(structDirectives);
        sections = List.copyOf(sections);
        expectations = List.copyOf(expectations);
    }

    /// Returns this file run metered (milestone 8 plan, step 1): on a metered engine, under its own limits.
    TestScript asMetered() {
        return new TestScript(
                sourceName,
                classDirectives,
                structDirectives,
                loadTogether,
                true,
                transactional,
                noRoundTrip,
                engineOptions,
                restoreEngine,
                sections,
                expectations);
    }

    /// Returns this file with each snippet section run in its own transaction (milestone 8 design 16.2 point 3).
    TestScript asTransactional() {
        return new TestScript(
                sourceName,
                classDirectives,
                structDirectives,
                loadTogether,
                metered,
                true,
                noRoundTrip,
                engineOptions,
                restoreEngine,
                sections,
                expectations);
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

    /// Returns the `// setup: hostarray` steps of every section, in file order: the file's engine declares their host
    /// arrays (milestone 5 design 6).
    List<SetupStep.DefineHostArray> hostArrays() {
        return sections.stream()
                .flatMap(section -> section.setup().stream())
                .filter(SetupStep.DefineHostArray.class::isInstance)
                .map(SetupStep.DefineHostArray.class::cast)
                .toList();
    }

    /// Returns the batches of the file: each run of consecutive reload sections, or of consecutive restore
    /// sections, in file order (milestone 7 design 16.6).
    List<List<BatchSection>> batches() {
        var batches = new ArrayList<List<BatchSection>>();
        @Nullable List<BatchSection> current = null;
        for (var section : sections) {
            if (!(section instanceof BatchSection batchSection)) {
                current = null;
                continue;
            }
            if (current == null || current.getFirst().route() != batchSection.route()) {
                current = new ArrayList<>();
                batches.add(current);
            }
            current.add(batchSection);
        }
        return batches;
    }

    List<ExpectedInstallTrap> expectedInstallTraps() {
        return expectations.stream()
                .filter(ExpectedInstallTrap.class::isInstance)
                .map(ExpectedInstallTrap.class::cast)
                .toList();
    }

    Optional<ExpectedTrap> expectedTrap() {
        return expectations.stream()
                .filter(ExpectedTrap.class::isInstance)
                .map(ExpectedTrap.class::cast)
                .findFirst();
    }

    Optional<Expectation.ExpectedFaults> expectedFaults() {
        return expectations.stream()
                .filter(Expectation.ExpectedFaults.class::isInstance)
                .map(Expectation.ExpectedFaults.class::cast)
                .findFirst();
    }

    Optional<Expectation.ExpectedCoroutines> expectedCoroutines() {
        return expectations.stream()
                .filter(Expectation.ExpectedCoroutines.class::isInstance)
                .map(Expectation.ExpectedCoroutines.class::cast)
                .findFirst();
    }

    List<Expectation.ExpectedTrapFunction> expectedTrapFunctions() {
        return expectations.stream()
                .filter(Expectation.ExpectedTrapFunction.class::isInstance)
                .map(Expectation.ExpectedTrapFunction.class::cast)
                .toList();
    }

    Optional<ExpectedTrapOwner> expectedTrapOwner() {
        return expectations.stream()
                .filter(ExpectedTrapOwner.class::isInstance)
                .map(ExpectedTrapOwner.class::cast)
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
    /// @param installTrap the trap its installation is expected to raise, if any (milestone 6 plan, refinement 3)
    /// @param inspections the definitions the host inspects after loading the module, in file order
    /// @param advances the ticks the host runs after loading the module, before its inspections, in file order
    record ModuleSection(
            String moduleName,
            String text,
            List<SetupStep> setup,
            @Nullable ExpectedInstallTrap installTrap,
            List<Inspect> inspections,
            List<Advance> advances)
            implements Section {

        ModuleSection {
            setup = List.copyOf(setup);
            inspections = List.copyOf(inspections);
            advances = List.copyOf(advances);
        }
    }

    /// One snippet of a test file (milestone 2 design 12.2), evaluated in the VM after the sections before it.
    ///
    /// @param expected the result the snippet must produce, from its `// snippet: TYPE` line; `null` when it names
    ///     a record
    /// @param record the fixture record whose struct the snippet must produce, returned as that record, when its
    ///     `// snippet: RECORD` line names one (milestone 4 design 8.3); `null` otherwise
    /// @param text the file's text with every line outside the section blanked
    /// @param setup the setup steps the host performs before evaluating the snippet, in file order
    /// @param inspections the definitions the host inspects after evaluating the snippet, in file order
    /// @param advances the ticks the host runs after evaluating the snippet, before its inspections, in file order
    /// @param module the installed module in whose scope the snippet runs as a console line, from its
    ///     `// snippet in MODULE: TYPE` line (milestone 9 design 5); `null` for the global scope
    record SnippetSection(
            @Nullable ExpectedResult expected,
            @Nullable Class<? extends Record> record,
            String text,
            List<SetupStep> setup,
            List<Inspect> inspections,
            List<Advance> advances,
            @Nullable String module)
            implements Section {

        SnippetSection {
            if ((expected == null) == (record == null)) {
                throw new IllegalArgumentException("a snippet section expects either a result or a record");
            }
            setup = List.copyOf(setup);
            inspections = List.copyOf(inspections);
            advances = List.copyOf(advances);
        }

        /// Returns the result the snippet must produce on an engine whose classes and records are `classes`: a
        /// record's struct is the engine's.
        ExpectedResult expectedOn(JavaClasses classes) {
            if (record != null) {
                return HostTypes.expectedResultOf(ScriptType.of(record), classes);
            }
            return requireNonNull(expected);
        }
    }

    /// `// inspect: NAME` (milestone 9 design 2): after its section ran, the host inspects the VM (`vm.inspect()`) and
    /// prints the definition `NAME` as `NAME: TYPE = VALUE`, or `NAME: TYPE` for one without a value: a
    /// definition of the section's module, or else a global one, or else `MODULE.NAME` for a definition of an
    /// installed module.
    ///
    /// @param line the 1-based line of the directive
    /// @param name the definition's name
    record Inspect(int line, String name) {}

    /// `// advance: SECONDS [xN]` (milestone 10): after its section ran, the host advances the VM by `seconds`
    /// (`vm.advance`), `times` times; `// advance: COUNT ticks [xN]`, by `ticks` ticks (`vm.advanceTicks`),
    /// `times` times.
    ///
    /// @param line the 1-based line of the directive
    /// @param seconds the seconds of each tick
    /// @param ticks the ticks of each advance, on a clock in ticks; -1 for an advance by seconds
    /// @param times the number of advances, at least 1
    record Advance(int line, float seconds, long ticks, int times) {}

    /// The way a batch of sections replaces and adds modules (milestone 7 design 16.6).
    enum Route {
        /// `// reload: name`: the batch is reloaded into the VM (`vm.reload`).
        RELOAD,
        /// `// restore: name`: the VM is saved and the save restored into a new VM with the batch's modules
        /// and the other installed ones (`vm.restore`), where the file goes on.
        RESTORE;

        /// Returns the word of the route in directives: `reload` or `restore`.
        String word() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /// One module of a batch: a new version of an installed module, or a new module, which the batch reloads or
    /// restores with the others of the batch (milestone 7 design 16.6).
    ///
    /// @param route how the batch replaces and adds modules
    /// @param line the line of the section's directive
    /// @param moduleName the module's name
    /// @param removed whether the section is `// restore: name removed`: the restore leaves its module out
    /// @param text the file's text with every line outside the section blanked
    /// @param setup the setup steps the host performs before the batch, in file order: only the first section of
    ///     a batch has any
    /// @param error the failure of the batch the section expects, if any
    record BatchSection(
            Route route,
            int line,
            String moduleName,
            boolean removed,
            String text,
            List<SetupStep> setup,
            @Nullable ExpectedBatchError error)
            implements Section {

        BatchSection {
            setup = List.copyOf(setup);
        }

        /// Returns whether the section holds anything besides blank lines and comments.
        boolean hasCode() {
            return text.lines().map(String::strip).anyMatch(line -> !line.isEmpty() && !line.startsWith("//"));
        }
    }
}
