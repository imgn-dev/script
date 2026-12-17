package be.imgn.script.testsuite;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.internal.runtime.ChildJvm;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;

/// Charges are a function of the program and its data (milestone 8 design 4.1, EB5, 16.3): each traced file
/// charges the same steps, bytes and depth, in the same order, and traps at the same charge ([ChargeTrace]) in a child
/// JVM that only interprets, where no compilation of the JIT can change what is charged, and when the VM is
/// saved and restored, or its modules reloaded, before its snippets, which rebuilds every map's index from its
/// entries rather than from its history. The traced files are those of `limits/` and the first of every other
/// directory, or every file under `-Dlimits.sweep=full` (plan refinements 9 and 13).
@ResourceLock(SuiteFiles.SUITE_RUN)
class DeterminismTest {

    /// The property that traces every file when it is [#FULL].
    private static final String SWEEP_PROPERTY = "limits.sweep";

    private static final String FULL = "full";

    /// The directory whose files are all traced.
    private static final String LIMITS = "limits/";

    private static final String SUITE_ROOT_PROPERTY = "script.suite.root";

    /// How long the child JVM may take, in minutes.
    private static final int CHILD_MINUTES = 5;

    @Test
    void anInterpretedJvmChargesTheSame(@TempDir Path directory)
            throws IOException, InterruptedException, URISyntaxException {
        var files = tracedFiles();
        var output = directory.resolve("fingerprints.txt");
        var arguments = new ArrayList<String>();
        arguments.add(output.toString());
        arguments.addAll(files);
        var child = ChildJvm.start(
                List.of("-Xint", "-D" + SUITE_ROOT_PROPERTY + "=" + SuiteFiles.suiteRoot()),
                DeterminismRun.class,
                arguments);

        var here = DeterminismRun.fingerprints(files);

        assertThat(child.waitFor(CHILD_MINUTES, TimeUnit.MINUTES)).isTrue();
        assertThat(child.exitValue()).isZero();
        var interpreted = new LinkedHashMap<String, String>();
        for (var line : Files.readAllLines(output)) {
            var separator = line.indexOf(DeterminismRun.SEPARATOR);
            interpreted.put(line.substring(0, separator), line.substring(separator + 1));
        }
        assertThat(interpreted).containsExactlyEntriesOf(here);
    }

    @Test
    void aSaveAndRestoreBeforeEachSnippetChangesNoCharge() {
        DeterminismRun.warmUp();
        var differences = new ArrayList<String>();
        for (var sourceName : tracedFiles()) {
            var script = DeterminismRun.scriptOf(sourceName);
            if (canRestoreBeforeSnippets(script)) {
                compare(sourceName, script, withSaveAndRestoreBeforeSnippets(script), differences);
            }
        }

        assertThat(differences).isEmpty();
    }

    @Test
    void aReloadBeforeTheSnippetsChangesNoCharge() {
        DeterminismRun.warmUp();
        var differences = new ArrayList<String>();
        for (var sourceName : tracedFiles()) {
            var script = DeterminismRun.scriptOf(sourceName);
            if (canReloadBeforeSnippets(script)) {
                compare(sourceName, script, withReloadBeforeSnippets(script), differences);
            }
        }

        assertThat(differences).isEmpty();
    }

    /// Adds to `differences` the file `sourceName` if `changed`, its script `script` with sections added, charges
    /// otherwise than `script`, or its run misses the file's expectations.
    private static void compare(String sourceName, TestScript script, TestScript changed, List<String> differences) {
        var plain = DeterminismRun.traced(script);
        var other = DeterminismRun.traced(changed);
        if (!other.fingerprint().equals(plain.fingerprint())
                || !other.mismatches().isEmpty()) {
            differences.add(sourceName + ": " + plain.fingerprint() + " before, " + other.fingerprint() + " after "
                    + other.mismatches());
        }
    }

    /// Returns the source names of the traced files, in file order.
    private static List<String> tracedFiles() {
        var full = FULL.equals(System.getProperty(SWEEP_PROPERTY));
        var firstByDirectory = new LinkedHashMap<String, String>();
        var traced = new ArrayList<String>();
        for (var file : SuiteFiles.scriptFiles()) {
            var sourceName = SuiteFiles.sourceNameOf(file);
            var directory = sourceName.substring(0, sourceName.lastIndexOf('/') + 1);
            if (full || sourceName.startsWith(LIMITS) || firstByDirectory.putIfAbsent(directory, sourceName) == null) {
                traced.add(sourceName);
            }
        }
        return traced;
    }

    /// Returns whether a save and restore can come before each snippet section of `script`: a file of snippets,
    /// without batches, whose modules are not loaded together and whose state round-trips.
    private static boolean canRestoreBeforeSnippets(TestScript script) {
        return hasSnippets(script)
                && !script.loadTogether()
                && script.noRoundTrip() == null
                && script.sections().stream().noneMatch(TestScript.BatchSection.class::isInstance);
    }

    /// Returns whether the modules of `script` can be reloaded before its first snippet section: a file of
    /// snippets, without batches, whose modules all installed.
    private static boolean canReloadBeforeSnippets(TestScript script) {
        return hasSnippets(script)
                && script.sections().stream().noneMatch(TestScript.BatchSection.class::isInstance)
                && script.sections().stream()
                        .filter(TestScript.ModuleSection.class::isInstance)
                        .map(TestScript.ModuleSection.class::cast)
                        .allMatch(module -> module.installTrap() == null);
    }

    private static boolean hasSnippets(TestScript script) {
        return script.sections().stream().anyMatch(TestScript.SnippetSection.class::isInstance);
    }

    /// Returns `script` with a save and restore before each of its snippet sections.
    private static TestScript withSaveAndRestoreBeforeSnippets(TestScript script) {
        var sections = new ArrayList<TestScript.Section>();
        for (var section : script.sections()) {
            if (section instanceof TestScript.SnippetSection snippet) {
                var setup = new ArrayList<SetupStep>();
                setup.add(new SetupStep.SaveAndRestore(1));
                setup.addAll(snippet.setup());
                sections.add(new TestScript.SnippetSection(
                        snippet.expected(),
                        snippet.record(),
                        snippet.text(),
                        setup,
                        snippet.inspections(),
                        snippet.advances(),
                        snippet.module()));
            } else {
                sections.add(section);
            }
        }
        return withSections(script, sections);
    }

    /// Returns `script` with every module it installs reloaded, unchanged, in one batch before its first snippet
    /// section.
    private static TestScript withReloadBeforeSnippets(TestScript script) {
        var sections = new ArrayList<TestScript.Section>();
        var modules = new ArrayList<TestScript.ModuleSection>();
        var reloaded = false;
        for (var section : script.sections()) {
            if (section instanceof TestScript.ModuleSection module) {
                modules.add(module);
            } else if (!reloaded) {
                for (var module : modules) {
                    sections.add(new TestScript.BatchSection(
                            TestScript.Route.RELOAD, 1, module.moduleName(), false, module.text(), List.of(), null));
                }
                reloaded = true;
            }
            sections.add(section);
        }
        return withSections(script, sections);
    }

    private static TestScript withSections(TestScript script, List<TestScript.Section> sections) {
        return new TestScript(
                script.sourceName(),
                script.classDirectives(),
                script.structDirectives(),
                script.loadTogether(),
                script.metered(),
                script.transactional(),
                script.noRoundTrip(),
                script.engineOptions(),
                script.restoreEngine(),
                sections,
                script.expectations());
    }
}
