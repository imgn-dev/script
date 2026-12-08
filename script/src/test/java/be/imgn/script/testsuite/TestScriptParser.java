package be.imgn.script.testsuite;

import be.imgn.script.Diagnostic;
import be.imgn.script.internal.compiler.ModuleNames;
import be.imgn.script.testsuite.Expectation.ExpectedDiagnostic;
import be.imgn.script.testsuite.Expectation.ExpectedOutput;
import be.imgn.script.testsuite.Expectation.ExpectedTrap;
import be.imgn.script.testsuite.TestScript.ModuleSection;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/// Reads a test file: its expectations and its module sections, following `src/test/scripts/README.md`.
///
/// Any comment that starts with the word `expect`, `setup` or `module` followed by a space or a colon is a directive;
/// a directive that does not parse fails the test, so that a typo cannot silently drop an expectation.
final class TestScriptParser {

    private static final Pattern DIRECTIVE_START = Pattern.compile("^(expect|setup|module)[ :].*");
    private static final Pattern OUTPUT = Pattern.compile("^expect:(.*)$");
    private static final Pattern ESCAPED_OUTPUT = Pattern.compile("^expect escaped:(.*)$");
    private static final Pattern DIAGNOSTIC =
            Pattern.compile("^expect (error|warning) ([EW]\\d{4})(?: at (\\d+):(\\d+))?: (.+)$");
    private static final Pattern TRAP = Pattern.compile("^expect trap: (.+)$");
    private static final Pattern MODULE = Pattern.compile("^module: (\\S+)$");
    private static final String SCRIPT_EXTENSION = ".script";

    private final String sourceName;
    private final List<Expectation> expectations = new ArrayList<>();
    private final List<ModuleStart> moduleStarts = new ArrayList<>();

    private TestScriptParser(String sourceName) {
        this.sourceName = sourceName;
    }

    /// Parses a test file. `sourceName` is its path relative to the suite root, with `/` separators.
    static TestScript parse(String sourceName, String fileText) {
        var parser = new TestScriptParser(sourceName);
        var lines = fileText.replace("\r\n", "\n").split("\n", -1);
        for (var index = 0; index < lines.length; index++) {
            parser.parseLine(lines[index], index + 1);
        }
        var sections = parser.splitSections(lines);
        var script = new TestScript(sourceName, sections, parser.expectations);
        ScriptRules.validate(script);
        return script;
    }

    /// Returns the module name of a test file without sections: its file name without the extension, which must be
    /// a valid module name.
    static String defaultModuleName(String sourceName) {
        var fileName = sourceName.substring(sourceName.lastIndexOf('/') + 1);
        var moduleName = fileName.substring(0, fileName.length() - SCRIPT_EXTENSION.length());
        if (!ModuleNames.isValid(moduleName)) {
            throw new TestScriptException("the file name '" + fileName + "' must be a valid module name: an identifier "
                    + "in lower camel case that is not a keyword");
        }
        return moduleName;
    }

    private void parseLine(String line, int lineNumber) {
        var comment = commentOf(line);
        if (comment == null || !DIRECTIVE_START.matcher(comment).matches()) {
            return;
        }
        if (comment.startsWith("module")) {
            parseModuleDirective(line, comment, lineNumber);
        } else if (comment.startsWith("setup")) {
            throw new TestScriptException("line " + lineNumber + ": no setup directive exists yet: // " + comment);
        } else {
            expectations.add(parseExpectation(comment, lineNumber));
        }
    }

    private void parseModuleDirective(String line, String comment, int lineNumber) {
        var module = MODULE.matcher(comment);
        if (!module.matches() || !line.strip().startsWith("//")) {
            throw new TestScriptException("line " + lineNumber + ": a module directive is '// module: name', alone on "
                    + "its line: // " + comment);
        }
        moduleStarts.add(new ModuleStart(lineNumber, module.group(1)));
    }

    private static Expectation parseExpectation(String comment, int lineNumber) {
        var output = OUTPUT.matcher(comment);
        if (output.matches()) {
            return new ExpectedOutput(lineNumber, outputText(output.group(1)));
        }
        var escapedOutput = ESCAPED_OUTPUT.matcher(comment);
        if (escapedOutput.matches()) {
            return new ExpectedOutput(lineNumber, EscapedText.decode(outputText(escapedOutput.group(1)), lineNumber));
        }
        var diagnostic = DIAGNOSTIC.matcher(comment);
        if (diagnostic.matches()) {
            return parseDiagnostic(diagnostic, lineNumber);
        }
        var trap = TRAP.matcher(comment);
        if (trap.matches()) {
            return new ExpectedTrap(lineNumber, trap.group(1).strip());
        }
        throw new TestScriptException("line " + lineNumber + ": malformed directive: // " + comment);
    }

    /// The text after `expect:` without the one separating space, and without trailing whitespace, which editors
    /// strip anyway.
    private static String outputText(String afterColon) {
        var text = afterColon.startsWith(" ") ? afterColon.substring(1) : afterColon;
        return text.stripTrailing();
    }

    private static ExpectedDiagnostic parseDiagnostic(Matcher diagnostic, int lineNumber) {
        var severity = diagnostic.group(1).equals("error") ? Diagnostic.Severity.ERROR : Diagnostic.Severity.WARNING;
        var code = diagnostic.group(2);
        var codeMatchesSeverity = code.startsWith(severity == Diagnostic.Severity.ERROR ? "E" : "W");
        if (!codeMatchesSeverity) {
            throw new TestScriptException("line " + lineNumber + ": code " + code + " does not match the severity '"
                    + severity.label() + "'");
        }
        var hasPosition = diagnostic.group(3) != null;
        var line = hasPosition ? Integer.parseInt(diagnostic.group(3)) : lineNumber;
        var column = hasPosition ? Integer.parseInt(diagnostic.group(4)) : ExpectedDiagnostic.ANY_COLUMN;
        var message = diagnostic.group(5).stripTrailing();
        return new ExpectedDiagnostic(lineNumber, severity, code, message, line, column);
    }

    private List<ModuleSection> splitSections(String[] lines) {
        if (moduleStarts.isEmpty()) {
            return List.of(new ModuleSection(defaultModuleName(sourceName), String.join("\n", lines)));
        }
        var sections = new ArrayList<ModuleSection>();
        var firstStart = moduleStarts.getFirst().line();
        if (hasCode(lines, 1, firstStart - 1)) {
            sections.add(new ModuleSection(defaultModuleName(sourceName), keepLines(lines, 1, firstStart - 1)));
        }
        var names = new HashSet<String>();
        for (var index = 0; index < moduleStarts.size(); index++) {
            var start = moduleStarts.get(index);
            var lastLine = index + 1 < moduleStarts.size()
                    ? moduleStarts.get(index + 1).line() - 1
                    : lines.length;
            checkSectionName(start, names);
            sections.add(new ModuleSection(start.moduleName(), keepLines(lines, start.line() + 1, lastLine)));
        }
        return sections;
    }

    private static void checkSectionName(ModuleStart start, Set<String> names) {
        if (!ModuleNames.isValid(start.moduleName())) {
            throw new TestScriptException(
                    "line " + start.line() + ": '" + start.moduleName() + "' is not a valid module name");
        }
        if (!names.add(start.moduleName())) {
            throw new TestScriptException("line " + start.line() + ": duplicate module '" + start.moduleName() + "'");
        }
    }

    /// Returns whether lines `first` to `last` (1-based, inclusive) hold anything besides blank lines and comments.
    private static boolean hasCode(String[] lines, int first, int last) {
        for (var lineNumber = first; lineNumber <= last; lineNumber++) {
            var stripped = lines[lineNumber - 1].strip();
            if (!stripped.isEmpty() && !stripped.startsWith("//")) {
                return true;
            }
        }
        return false;
    }

    /// Returns the file's text with only lines `first` to `last` kept and every other line blanked, so that line
    /// numbers stay those of the file.
    private static String keepLines(String[] lines, int first, int last) {
        var kept = new String[lines.length];
        for (var index = 0; index < lines.length; index++) {
            var lineNumber = index + 1;
            kept[index] = lineNumber >= first && lineNumber <= last ? lines[index] : "";
        }
        return String.join("\n", kept);
    }

    /// Returns the text after the first `//` of the line, without leading spaces, or `null` if there is none.
    private static @Nullable String commentOf(String line) {
        var commentStart = line.indexOf("//");
        return commentStart < 0 ? null : line.substring(commentStart + 2).stripLeading();
    }

    private record ModuleStart(int line, String moduleName) {}
}
