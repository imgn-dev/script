package be.imgn.script.testsuite;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/// Locates the script test suite and the documents it is checked against, from system properties the build sets.
final class SuiteFiles {

    static final String SCRIPT_EXTENSION = ".script";
    static final String README = "README.md";

    /// The resource of the classes that run every suite file ([ScriptSuiteTest], [LimitSweepTest]): the files
    /// change the static fields of the fixture classes, so no two such classes run at once.
    static final String SUITE_RUN = "the static state of the fixture classes";

    private static final String SUITE_ROOT_PROPERTY = "script.suite.root";
    private static final String DOCS_ROOT_PROPERTY = "script.docs.root";

    private SuiteFiles() {}

    static Path suiteRoot() {
        return existingDirectory(SUITE_ROOT_PROPERTY);
    }

    static Path docsRoot() {
        return existingDirectory(DOCS_ROOT_PROPERTY);
    }

    /// Returns the entries of `directory`, sorted by name so that the suite always runs in the same order.
    static List<Path> childrenOf(Path directory) {
        try (Stream<Path> children = Files.list(directory)) {
            return children.sorted(
                            Comparator.comparing(path -> path.getFileName().toString()))
                    .toList();
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    /// Returns every test file under the suite root.
    static List<Path> scriptFiles() {
        try (Stream<Path> files = Files.walk(suiteRoot())) {
            return files.filter(path -> path.getFileName().toString().endsWith(SCRIPT_EXTENSION))
                    .sorted()
                    .toList();
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    /// Returns the path of `file` relative to the suite root, with `/` separators: the source name of its modules.
    static String sourceNameOf(Path file) {
        return suiteRoot().relativize(file).toString().replace('\\', '/');
    }

    static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    private static Path existingDirectory(String property) {
        var value = System.getProperty(property);
        if (value == null) {
            throw new IllegalStateException("system property " + property + " is not set; the Surefire configuration "
                    + "in script/pom.xml sets it");
        }
        var directory = Path.of(value);
        if (!Files.isDirectory(directory)) {
            throw new IllegalStateException(property + " is not a directory: " + directory);
        }
        return directory;
    }
}
