package be.imgn.script.docs;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/// A `script` block of the guide, read: its modules, and the outcome its comments state, with the syntax of the
/// script test suite (`script/src/test/scripts/README.md`), of which the guide uses a part:
///
/// - `// expect: text`: the block prints the line `text` (`// expect:` alone, an empty line);
/// - `// expect error E0202: message` and `// expect warning W0001: message`: compiling reports this diagnostic,
///   starting on the comment's line;
/// - `// expect trap: description`: running the block traps on the comment's line;
/// - `// module: name`, alone on its line: starts a module of that name, which ends at the next one; a dotted name
///   (`monsters.skeleton`) is a script in a folder (`monsters/skeleton.script`). Code before
///   the first is the module `main`.
///
/// As in the suite, the first `//` of a line starts its comment, and a comment that starts with `expect` or
/// `module` followed by a space or a colon is a directive, which must parse.
///
/// @param modules the modules, in the order they load
/// @param output the lines the block prints
/// @param diagnostics the diagnostics compiling reports, each as `line N: error CODE: message`
/// @param trap the trap, as `line N: description`, or `null` if the block runs to its end
/// @param problems the directives that do not parse
record ScriptBlock(
        List<Module> modules,
        List<String> output,
        List<String> diagnostics,
        @Nullable String trap,
        List<String> problems) {

    /// The module of the code before the first `// module:` line.
    static final String MAIN = "main";

    private static final Pattern DIRECTIVE = Pattern.compile("(expect|module)[ :].*");
    private static final Pattern OUTPUT = Pattern.compile("expect:(.*)");
    private static final Pattern DIAGNOSTIC = Pattern.compile("expect (error|warning) ([EW]\\d{4}): (.+)");
    private static final Pattern TRAP = Pattern.compile("expect trap: (.+)");
    private static final Pattern MODULE =
            Pattern.compile("module: ([A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*)*)");

    /// Reads a block from its lines.
    static ScriptBlock read(List<String> lines) {
        var reader = new Reader();
        for (var i = 0; i < lines.size(); i++) {
            reader.line(i + 1, lines.get(i));
        }
        return new ScriptBlock(
                modules(lines, reader.moduleStarts, reader.moduleNames),
                reader.output,
                reader.diagnostics,
                reader.trap,
                reader.problems);
    }

    // Each module's text keeps the lines before it blank, so that the lines of its diagnostics and traps are the
    // block's.
    private static List<Module> modules(List<String> lines, List<Integer> starts, List<String> names) {
        var modules = new ArrayList<Module>();
        var first = starts.isEmpty() ? lines.size() : starts.getFirst();
        if (lines.subList(0, first).stream().anyMatch(ScriptBlock::isCode)) {
            modules.add(module(MAIN, lines, 0, first));
        }
        for (var i = 0; i < starts.size(); i++) {
            var end = i + 1 < starts.size() ? starts.get(i + 1) : lines.size();
            modules.add(module(names.get(i), lines, starts.get(i), end));
        }
        return modules;
    }

    private static Module module(String name, List<String> lines, int from, int to) {
        return new Module(name, "\n".repeat(from) + String.join("\n", lines.subList(from, to)) + "\n");
    }

    private static boolean isCode(String line) {
        return !line.isBlank() && !line.strip().startsWith("//");
    }

    /// A module of a block.
    ///
    /// @param name its name
    /// @param text its source, with the block's lines before it blank
    record Module(String name, String text) {}

    private static final class Reader {

        private final List<String> output = new ArrayList<>();
        private final List<String> diagnostics = new ArrayList<>();
        private final List<String> problems = new ArrayList<>();
        private final List<Integer> moduleStarts = new ArrayList<>();
        private final List<String> moduleNames = new ArrayList<>();
        private @Nullable String trap;

        void line(int number, String line) {
            var start = line.indexOf("//");
            if (start < 0) {
                return;
            }
            var comment = line.substring(start + 2).stripLeading();
            if (!DIRECTIVE.matcher(comment).matches()) {
                return;
            }
            var output = OUTPUT.matcher(comment);
            var diagnostic = DIAGNOSTIC.matcher(comment);
            var trapMatcher = TRAP.matcher(comment);
            var module = MODULE.matcher(comment);
            if (output.matches()) {
                var text = output.group(1);
                this.output.add((text.startsWith(" ") ? text.substring(1) : text).stripTrailing());
            } else if (diagnostic.matches()) {
                diagnostics.add("line " + number + ": " + diagnostic.group(1) + " " + diagnostic.group(2) + ": "
                        + diagnostic.group(3).strip());
            } else if (trapMatcher.matches() && trap == null) {
                trap = "line " + number + ": " + trapMatcher.group(1).strip();
            } else if (module.matches() && line.substring(0, start).isBlank()) {
                moduleStarts.add(number - 1);
                moduleNames.add(module.group(1));
            } else {
                problems.add("line " + number + ": a directive that does not parse, or a second trap, or a module line"
                        + " after code: //" + line.substring(start + 2));
            }
        }
    }
}
