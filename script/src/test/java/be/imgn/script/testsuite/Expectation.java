package be.imgn.script.testsuite;

import static java.util.Objects.requireNonNull;

import be.imgn.script.Diagnostic;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/// One expectation stated by a comment in a test file.
sealed interface Expectation {

    /// The 1-based line of the comment that states the expectation.
    int commentLine();

    /// `// expect: text` (or `// expect escaped: text`): the program prints this line.
    record ExpectedOutput(int commentLine, String text) implements Expectation {}

    /// `// expect error E0202: message` (or `warning`, optionally `at line:column`).
    ///
    /// @param line the line where the diagnostic's span must start
    /// @param column the expected column, or [#ANY_COLUMN] when the directive gives none
    record ExpectedDiagnostic(
            int commentLine, Diagnostic.Severity severity, String code, String message, int line, int column)
            implements Expectation {

        static final int ANY_COLUMN = 0;

        boolean matches(Diagnostic diagnostic) {
            var location = requireNonNull(diagnostic.location());
            return diagnostic.severity() == severity
                    && diagnostic.code().equals(code)
                    && diagnostic.message().equals(message)
                    && location.line() == line
                    && (column == ANY_COLUMN || location.column() == column);
        }

        String describe() {
            var position = column == ANY_COLUMN ? "line " + line : line + ":" + column;
            return severity.label() + " at " + position + ": " + code + " " + message;
        }
    }

    /// `// expect trap: description`: running the program traps here.
    record ExpectedTrap(int commentLine, String description) implements Expectation {}

    /// `// expect trap owner: NAME` (milestone 8 design 16.1): the file's expected trap names the module `NAME` in its
    /// `budgetOwner()`, the module its call's budget was granted to.
    record ExpectedTrapOwner(int commentLine, String owner) implements Expectation {}

    /// `// expect trap function: KIND MODULE NAME` or `// expect trap entry: KIND MODULE NAME`: the file's expected
    /// trap names this function in its `function()` or its `entryPoint()`, `KIND` the function's kind in lower
    /// case (`function`, `lambda`, `handler`...), `NAME` the rest of the line.
    ///
    /// @param entryPoint whether the comment names the entry point rather than the function at fault
    /// @param function the kind, the module and the name, separated by single spaces
    record ExpectedTrapFunction(int commentLine, boolean entryPoint, String function) implements Expectation {}

    /// `// expect faults: NAME=N ...` (milestone 8 design 16.1): at the end of the file, each module named has the
    /// fault count given (`vm.faultCount`).
    ///
    /// @param counts the expected count of each module, in the comment's order
    record ExpectedFaults(int commentLine, Map<String, Long> counts) implements Expectation {

        public ExpectedFaults {
            counts = Collections.unmodifiableMap(new LinkedHashMap<>(counts));
        }
    }

    /// `// expect coroutines: N` (milestone 10): at the end of the file, `N` coroutines live.
    record ExpectedCoroutines(int commentLine, int count) implements Expectation {}

    /// `// expect install trap: description` (milestone 6 plan, refinement 3): the installation of the module section
    /// the comment is in traps with this description, its innermost script frame on the comment's line, and the
    /// file goes on with the next section.
    record ExpectedInstallTrap(int commentLine, String description) implements Expectation {}

    /// `// expect reload error: message` or `// expect restore error: message` (milestone 7 design 16.6): the
    /// batch of the section the comment is in fails with an exception whose message's first line is `message`, and
    /// leaves the VM as it was; the file goes on in it.
    ///
    /// @param route the route the comment names, which must be its section's
    record ExpectedBatchError(int commentLine, TestScript.Route route, String message) implements Expectation {}
}
