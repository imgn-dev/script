package be.imgn.script.testsuite;

import static org.junit.jupiter.api.DynamicContainer.dynamicContainer;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.parallel.ResourceLock;

/// Runs the script test suite: one dynamic container per directory of `src/test/scripts`, one dynamic test per
/// `.script` file, each carrying its file's URI so that IDEs and reports link to the script.
///
/// Every class a file compiles, and at the end every unit of the engines, is checked against the committed
/// digest of milestone 7's classes ([ClassDigests]).
///
/// The class name ends in `Test` so that Surefire's default includes run it.
@ResourceLock(SuiteFiles.SUITE_RUN)
class ScriptSuiteTest {

    @TestFactory
    Stream<DynamicNode> scriptSuite() {
        var root = SuiteFiles.suiteRoot();
        var files = SuiteFiles.childrenOf(root).stream()
                .filter(path -> !isReadme(path))
                .map(ScriptSuiteTest::nodeFor);
        // Last, once every file has run: the engines' own units.
        var engineUnits = dynamicTest("unmetered engine units", ScriptSuiteTest::checkEngineUnits);
        return Stream.concat(files, Stream.of(engineUnits));
    }

    private static DynamicNode nodeFor(Path path) {
        var name = path.getFileName().toString();
        if (Files.isDirectory(path)) {
            var children = SuiteFiles.childrenOf(path).stream().map(ScriptSuiteTest::nodeFor);
            return dynamicContainer(name, path.toUri(), children);
        }
        if (!name.endsWith(SuiteFiles.SCRIPT_EXTENSION)) {
            return dynamicTest(name, path.toUri(), () -> {
                throw new AssertionError("only .script files and the README belong in the suite: " + path);
            });
        }
        return dynamicTest(name, path.toUri(), () -> runScript(path));
    }

    private static void runScript(Path file) {
        var script = TestScriptParser.parse(SuiteFiles.sourceNameOf(file), SuiteFiles.read(file));
        var outcome = StandardTestHost.run(script);
        var mismatches = new ArrayList<>(OutcomeComparison.mismatches(script, outcome));
        mismatches.addAll(ClassDigests.fileProblems(script.sourceName(), outcome.classes()));
        if (!mismatches.isEmpty()) {
            throw new AssertionError(String.join("\n", mismatches));
        }
    }

    /// Checks the digests of the engine units the suite's engines compiled ([ClassDigests]).
    private static void checkEngineUnits() {
        var problems = ClassDigests.engineProblems();
        if (!problems.isEmpty()) {
            throw new AssertionError(String.join("\n", problems));
        }
    }

    private static boolean isReadme(Path path) {
        return path.getFileName().toString().equals(SuiteFiles.README) && Files.isRegularFile(path);
    }
}
