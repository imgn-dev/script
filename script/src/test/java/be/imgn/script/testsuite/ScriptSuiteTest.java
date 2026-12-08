package be.imgn.script.testsuite;

import static org.junit.jupiter.api.DynamicContainer.dynamicContainer;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.TestFactory;

/// Runs the script test suite: one dynamic container per directory of `src/test/scripts`, one dynamic test per
/// `.script` file, each carrying its file's URI so that IDEs and reports link to the script.
///
/// The class name ends in `Test` so that Surefire's default includes run it.
class ScriptSuiteTest {

    @TestFactory
    Stream<DynamicNode> scriptSuite() {
        var root = SuiteFiles.suiteRoot();
        return SuiteFiles.childrenOf(root).stream()
                .filter(path -> !isReadme(path))
                .map(ScriptSuiteTest::nodeFor);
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
        var mismatches = OutcomeComparison.mismatches(script, outcome);
        if (!mismatches.isEmpty()) {
            throw new AssertionError(String.join("\n", mismatches));
        }
    }

    private static boolean isReadme(Path path) {
        return path.getFileName().toString().equals(SuiteFiles.README) && Files.isRegularFile(path);
    }
}
