package be.imgn.script.testsuite;

import be.imgn.script.Diagnostic;
import be.imgn.script.internal.compiler.ModuleNames;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.ExpectedResult;
import be.imgn.script.testsuite.Expectation.ExpectedBatchError;
import be.imgn.script.testsuite.Expectation.ExpectedDiagnostic;
import be.imgn.script.testsuite.Expectation.ExpectedFaults;
import be.imgn.script.testsuite.Expectation.ExpectedInstallTrap;
import be.imgn.script.testsuite.Expectation.ExpectedOutput;
import be.imgn.script.testsuite.Expectation.ExpectedTrap;
import be.imgn.script.testsuite.Expectation.ExpectedTrapOwner;
import be.imgn.script.testsuite.TestScript.BatchSection;
import be.imgn.script.testsuite.TestScript.ModuleSection;
import be.imgn.script.testsuite.TestScript.Section;
import be.imgn.script.testsuite.TestScript.SnippetSection;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/// Reads a test file: its expectations, its module and snippet sections and its setup steps, following
/// `src/test/scripts/README.md`.
///
/// Any comment that starts with the word `expect`, `setup`, `module` or `snippet` followed by a space or a colon is a
/// directive; a directive that does not parse fails the test, so that a typo cannot silently drop an expectation.
final class TestScriptParser {

    private static final Pattern DIRECTIVE_START =
            Pattern.compile("^(expect|setup|module|snippet)[ :].*|(reload|restore|inspect|advance):.*");
    private static final Pattern OUTPUT = Pattern.compile("^expect:(.*)$");
    private static final Pattern ESCAPED_OUTPUT = Pattern.compile("^expect escaped:(.*)$");
    private static final Pattern DIAGNOSTIC =
            Pattern.compile("^expect (error|warning) ([EW]\\d{4})(?: at (\\d+):(\\d+))?: (.+)$");
    private static final Pattern TRAP = Pattern.compile("^expect (install )?trap: (.+)$");
    private static final Pattern TRAP_OWNER = Pattern.compile("^expect trap owner: (\\S+)$");
    private static final Pattern TRAP_FUNCTION = Pattern.compile("^expect trap (function|entry): (\\S+ \\S+ .+)$");
    private static final Pattern FAULTS = Pattern.compile("^expect faults: (.+)$");
    private static final Pattern FAULT_COUNT = Pattern.compile("([\\w.]+)=([0-9]+) *");
    private static final Pattern BATCH_ERROR = Pattern.compile("^expect (reload|restore) error: (.+)$");
    private static final Pattern MODULE = Pattern.compile("^module: (\\S+)$");
    private static final Pattern INSPECT = Pattern.compile("^inspect: (\\S+)$");
    private static final Pattern ADVANCE =
            Pattern.compile("^advance: ([0-9]+(?:\\.[0-9]+)?)( ticks?)?(?: x([1-9][0-9]*))?$");
    private static final Pattern COROUTINES = Pattern.compile("^expect coroutines: ([0-9]+)$");
    private static final Pattern SNIPPET = Pattern.compile("^snippet(?: in ([\\w.]+))?: (\\w+)$");
    private static final Pattern BATCH = Pattern.compile("^(reload|restore): (\\S+)( removed)?$");
    private static final Pattern LOAD_TOGETHER = Pattern.compile("^setup: load together\\s*$");
    private static final Pattern METERED = Pattern.compile("^setup: metered\\s*$");
    private static final Pattern TRANSACTIONAL = Pattern.compile("^setup: transactional\\s*$");
    private static final Pattern NO_ROUND_TRIP = Pattern.compile("^setup: no round trip(?:: (.*\\S))?\\s*$");
    private static final Pattern RESTORE_ENGINE = Pattern.compile("^setup: restore engine (.*\\S)\\s*$");
    private static final Pattern ENGINE = Pattern.compile("^setup: engine (.*\\S)\\s*$");
    private static final String SCRIPT_EXTENSION = ".script";

    private static final Map<String, ExpectedResult> SNIPPET_RESULTS = Map.of(
            "i32", ExpectedResult.of(BuiltinType.I32),
            "i64", ExpectedResult.of(BuiltinType.I64),
            "f32", ExpectedResult.of(BuiltinType.F32),
            "bool", ExpectedResult.of(BuiltinType.BOOL),
            "string", ExpectedResult.of(BuiltinType.STRING),
            "void", ExpectedResult.of(BuiltinType.UNIT),
            "any", ExpectedResult.ANY);

    private final String sourceName;
    private final List<Expectation> expectations = new ArrayList<>();
    private final List<SectionStart> sectionStarts = new ArrayList<>();
    private final List<SetupStep> setupSteps = new ArrayList<>();
    private final List<TestScript.Inspect> inspections = new ArrayList<>();
    private final List<TestScript.Advance> advances = new ArrayList<>();
    private final List<ClassDirective> classDirectives = new ArrayList<>();
    private final List<StructDirective> structDirectives = new ArrayList<>();
    private final Map<String, Class<?>> classNames = new HashMap<>(FixtureClasses.classes());
    private boolean codeSeen;
    private boolean loadTogether;
    private boolean metered;
    private boolean transactional;
    private @Nullable String noRoundTrip;
    private RestoreEngine restoreEngine = RestoreEngine.SAME;
    private EngineOptions engineOptions = EngineOptions.DEFAULT;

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
        var script = new TestScript(
                sourceName,
                parser.classDirectives,
                parser.structDirectives,
                parser.loadTogether,
                parser.metered || parser.setupSteps.stream().anyMatch(SetupStep.Limits.class::isInstance),
                parser.transactional,
                parser.noRoundTrip,
                parser.engineOptions,
                parser.restoreEngine,
                sections,
                parser.expectations);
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
        var stripped = line.strip();
        codeSeen |= !stripped.isEmpty() && !stripped.startsWith("//");
        if (comment == null || !DIRECTIVE_START.matcher(comment).matches()) {
            return;
        }
        if (comment.startsWith("module")) {
            parseModuleDirective(line, comment, lineNumber);
        } else if (comment.startsWith("snippet")) {
            parseSnippetDirective(line, comment, lineNumber);
        } else if (comment.startsWith("reload") || comment.startsWith("restore")) {
            parseBatchDirective(line, comment, lineNumber);
        } else if (comment.startsWith("setup")) {
            parseSetupDirective(line, comment, lineNumber);
        } else if (comment.startsWith("inspect")) {
            parseInspectDirective(line, comment, lineNumber);
        } else if (comment.startsWith("advance")) {
            parseAdvanceDirective(line, comment, lineNumber);
        } else {
            expectations.add(parseExpectDirective(comment, lineNumber));
        }
    }

    /// Reads an `expect` directive.
    private static Expectation parseExpectDirective(String comment, int lineNumber) {
        if (BATCH_ERROR.matcher(comment).matches()) {
            return parseBatchError(comment, lineNumber);
        }
        var counts = parseCounts(comment, lineNumber);
        if (counts != null) {
            return counts;
        }
        var trapDetail = parseTrapDetail(comment, lineNumber);
        return trapDetail != null ? trapDetail : parseExpectation(comment, lineNumber);
    }

    /// Reads `// expect trap owner: NAME`, `// expect trap function: ...` or `// expect trap entry: ...`; returns
    /// `null` for any other directive.
    private static @Nullable Expectation parseTrapDetail(String comment, int lineNumber) {
        if (TRAP_OWNER.matcher(comment).matches()) {
            return new ExpectedTrapOwner(lineNumber, comment.substring(comment.indexOf(':') + 2));
        }
        var function = TRAP_FUNCTION.matcher(comment);
        return function.matches()
                ? new Expectation.ExpectedTrapFunction(
                        lineNumber, function.group(1).equals("entry"), function.group(2))
                : null;
    }

    /// Reads `// expect faults: NAME=N ...` or `// expect coroutines: N`; returns `null` for any other directive.
    private static @Nullable Expectation parseCounts(String comment, int lineNumber) {
        if (FAULTS.matcher(comment).matches()) {
            return parseFaults(comment, lineNumber);
        }
        if (COROUTINES.matcher(comment.stripTrailing()).matches()) {
            var count = comment.substring(comment.indexOf(':') + 1).strip();
            return new Expectation.ExpectedCoroutines(lineNumber, Integer.parseInt(count));
        }
        return null;
    }

    /// Reads `// expect faults: NAME=N ...` (milestone 8 design 16.1).
    private static ExpectedFaults parseFaults(String comment, int lineNumber) {
        var counts = new LinkedHashMap<String, Long>();
        var text = comment.substring(comment.indexOf(':') + 1).strip();
        var count = FAULT_COUNT.matcher(text);
        var parsed = 0;
        while (parsed >= 0 && count.find() && count.start() == parsed) {
            var repeated = counts.put(count.group(1), Long.parseLong(count.group(2))) != null;
            parsed = repeated ? -1 : count.end();
        }
        if (parsed != text.length()) {
            throw new TestScriptException(
                    "line " + lineNumber + ": a fault count is NAME=N, each module once: // " + comment);
        }
        return new ExpectedFaults(lineNumber, counts);
    }

    private void parseModuleDirective(String line, String comment, int lineNumber) {
        var module = MODULE.matcher(comment);
        if (!module.matches() || !line.strip().startsWith("//")) {
            throw new TestScriptException("line " + lineNumber + ": a module directive is '// module: name', alone on "
                    + "its line: // " + comment);
        }
        sectionStarts.add(new ModuleStart(lineNumber, module.group(1)));
    }

    private void parseSnippetDirective(String line, String comment, int lineNumber) {
        var snippet = SNIPPET.matcher(comment);
        var name = snippet.matches() ? snippet.group(2) : "";
        var expected = SNIPPET_RESULTS.get(name);
        var record = FixtureClasses.structRecord(name);
        if ((expected == null && record == null) || !line.strip().startsWith("//")) {
            throw new TestScriptException("line " + lineNumber + ": a snippet directive is '// snippet: TYPE' or "
                    + "'// snippet in MODULE: TYPE', TYPE one of i32, i64, f32, bool, string, void and any, or the "
                    + "simple name of a fixture record, alone on its line: // " + comment);
        }
        sectionStarts.add(new SnippetStart(lineNumber, expected, record, snippet.group(1)));
    }

    /// Reads `// reload: name` or `// restore: name`, which starts a section of a batch (milestone 7 design
    /// 16.6).
    private void parseBatchDirective(String line, String comment, int lineNumber) {
        var batch = BATCH.matcher(comment);
        if (!batch.matches() || !line.strip().startsWith("//")) {
            throw new TestScriptException("line " + lineNumber + ": a batch directive is '// reload: name' or "
                    + "'// restore: name', or '// restore: name removed', alone on its line: // " + comment);
        }
        var route = batch.group(1).equals("reload") ? TestScript.Route.RELOAD : TestScript.Route.RESTORE;
        var removed = batch.group(3) != null;
        if (removed && route == TestScript.Route.RELOAD) {
            throw new TestScriptException("line " + lineNumber + ": a reload cannot remove a module: // " + comment);
        }
        sectionStarts.add(new BatchStart(lineNumber, route, batch.group(2), removed));
    }

    /// Reads `// expect reload error: message` or `// expect restore error: message` (milestone 7 design 16.6).
    private static ExpectedBatchError parseBatchError(String comment, int lineNumber) {
        var batchError = BATCH_ERROR.matcher(comment);
        if (!batchError.matches()) {
            throw new IllegalStateException("not an expected batch error: " + comment);
        }
        var route = batchError.group(1).equals("reload") ? TestScript.Route.RELOAD : TestScript.Route.RESTORE;
        return new ExpectedBatchError(lineNumber, route, batchError.group(2).strip());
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
            var description = trap.group(2).strip();
            return trap.group(1) == null
                    ? new ExpectedTrap(lineNumber, description)
                    : new ExpectedInstallTrap(lineNumber, description);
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

    private void parseSetupDirective(String line, String comment, int lineNumber) {
        if (!line.strip().startsWith("//")) {
            throw new TestScriptException(
                    "line " + lineNumber + ": a setup directive must be alone on its line: // " + comment);
        }
        if (LOAD_TOGETHER.matcher(comment).matches()) {
            parseLoadTogether(lineNumber);
        } else if (METERED.matcher(comment).matches()) {
            parseMetered(lineNumber);
        } else if (TRANSACTIONAL.matcher(comment).matches()) {
            parseTransactional(lineNumber);
        } else if (NO_ROUND_TRIP.matcher(comment).matches()) {
            parseNoRoundTrip(comment, lineNumber);
        } else if (RESTORE_ENGINE.matcher(comment).matches()) {
            parseRestoreEngine(comment, lineNumber);
        } else if (ENGINE.matcher(comment).matches()) {
            parseEngine(comment, lineNumber);
        } else if (ClassDirectiveParser.isClassDirective(comment)) {
            parseClassDirective(comment, lineNumber);
        } else if (StructDirectiveParser.isStructDirective(comment)) {
            parseStructDirective(comment, lineNumber);
        } else {
            setupSteps.add(SetupDirectiveParser.parse(comment, lineNumber, classNames));
        }
    }

    /// Reads `// inspect: NAME` (milestone 9 design 2), alone on its line inside a module or snippet section.
    private void parseInspectDirective(String line, String comment, int lineNumber) {
        var inspect = INSPECT.matcher(comment.stripTrailing());
        if (!line.strip().startsWith("//") || !inspect.matches()) {
            throw new TestScriptException("line " + lineNumber + ": malformed inspect directive, which names one "
                    + "definition alone on its line: // " + comment);
        }
        inspections.add(new TestScript.Inspect(lineNumber, inspect.group(1)));
    }

    /// Reads `// advance: SECONDS [xN]` (milestone 10) or `// advance: COUNT ticks [xN]`, alone on its line inside
    /// a module or snippet section.
    private void parseAdvanceDirective(String line, String comment, int lineNumber) {
        var advance = ADVANCE.matcher(comment.stripTrailing());
        if (!line.strip().startsWith("//") || !advance.matches()) {
            throw new TestScriptException("line " + lineNumber + ": malformed advance directive, which gives the "
                    + "seconds of a tick and optionally its count, alone on its line: // advance: 0.5 x3: // "
                    + comment);
        }
        var times = advance.group(3);
        var count = times == null ? 1 : Integer.parseInt(times);
        if (advance.group(2) != null) {
            advances.add(new TestScript.Advance(lineNumber, 0, Long.parseLong(advance.group(1)), count));
        } else {
            advances.add(new TestScript.Advance(lineNumber, Float.parseFloat(advance.group(1)), -1, count));
        }
    }

    /// Reads `// setup: load together`, which makes the file's module sections load as one batch (milestone 6
    /// design 6.4, 13): it comes before every section, every other setup directive and all code, once.
    private void parseLoadTogether(int lineNumber) {
        requireBeforeEverythingElse("load together", lineNumber);
        if (loadTogether) {
            throw new TestScriptException("line " + lineNumber + ": a second setup load together directive");
        }
        loadTogether = true;
    }

    /// Reads `// setup: metered`, which runs the file on a metered engine (milestone 8 plan, step 1): it comes
    /// before every section, every other setup directive and all code, once.
    private void parseMetered(int lineNumber) {
        requireBeforeEverythingElse("metered", lineNumber);
        if (metered) {
            throw new TestScriptException("line " + lineNumber + ": a second setup metered directive");
        }
        metered = true;
    }

    /// Reads `// setup: transactional`, which runs each snippet section of the file in its own transaction (milestone 8
    /// design 16.1): it comes before every section, every other setup directive and all code, once.
    private void parseTransactional(int lineNumber) {
        requireBeforeEverythingElse("transactional", lineNumber);
        if (transactional) {
            throw new TestScriptException("line " + lineNumber + ": a second setup transactional directive");
        }
        transactional = true;
    }

    /// Reads `// setup: no round trip: REFUSAL`, which says how the round trip of the file's end state fails, the
    /// start of the message of the save's or the restore's exception, which the host checks (milestone 7 plan,
    /// refinement 10): it comes before every section, every other setup directive and all code, once.
    private void parseNoRoundTrip(String comment, int lineNumber) {
        requireBeforeEverythingElse("no round trip", lineNumber);
        var matcher = NO_ROUND_TRIP.matcher(comment);
        if (!matcher.matches() || matcher.group(1) == null) {
            throw new TestScriptException("line " + lineNumber + ": a setup no round trip directive says how the round "
                    + "trip fails: // setup: no round trip: REFUSAL");
        }
        if (noRoundTrip != null) {
            throw new TestScriptException("line " + lineNumber + ": a second setup no round trip directive");
        }
        noRoundTrip = matcher.group(1);
    }

    /// Reads `// setup: restore engine EDIT`, which changes the engine of the file's restores of changed code
    /// ([RestoreEngine]): it comes before every section, every other setup directive and all code, as a class
    /// directive does.
    private void parseRestoreEngine(String comment, int lineNumber) {
        requireBeforeEverythingElse("restore engine", lineNumber);
        var matcher = RESTORE_ENGINE.matcher(comment);
        if (!matcher.matches()) {
            throw new IllegalStateException("not a restore engine directive: " + comment);
        }
        restoreEngine = restoreEngine.with(matcher.group(1), lineNumber, classNames);
    }

    /// Reads `// setup: engine EDIT`, which changes an option of the engine the file runs on ([EngineOptions]): it
    /// comes before every section, every other setup directive and all code, as a class directive does.
    private void parseEngine(String comment, int lineNumber) {
        requireBeforeEverythingElse("engine", lineNumber);
        var matcher = ENGINE.matcher(comment);
        if (!matcher.matches()) {
            throw new IllegalStateException("not an engine directive: " + comment);
        }
        engineOptions = engineOptions.with(matcher.group(1), lineNumber);
    }

    /// Reads a `// setup: class` directive, which configures the engine the file runs on: it must come before every
    /// section, every other setup directive and all code, and name each fixture class at most once. A class it
    /// renames goes by its new name in the directives after it.
    private void parseClassDirective(String comment, int lineNumber) {
        requireBeforeEverythingElse("class", lineNumber);
        var directive = ClassDirectiveParser.parse(comment, lineNumber);
        var fixture = directive.fixture();
        if (classDirectives.stream().anyMatch(earlier -> earlier.fixture().equals(fixture))) {
            throw new TestScriptException("line " + lineNumber + ": a second setup class directive for the fixture "
                    + "class " + fixture.getSimpleName());
        }
        classDirectives.add(directive);
        var scriptName = directive.scriptName();
        if (scriptName != null) {
            classNames.remove(fixture.getSimpleName());
            classNames.put(scriptName, fixture);
        }
    }

    /// Reads a `// setup: struct` or `// setup: record` directive, which configures the engine the file runs on as
    /// a class directive does, and names each fixture record at most once.
    private void parseStructDirective(String comment, int lineNumber) {
        requireBeforeEverythingElse("struct", lineNumber);
        var directive = StructDirectiveParser.parse(comment, lineNumber);
        var record = directive.record();
        if (structDirectives.stream().anyMatch(earlier -> earlier.record().equals(record))) {
            throw new TestScriptException("line " + lineNumber + ": a second setup struct directive for the fixture "
                    + "record " + record.getSimpleName());
        }
        structDirectives.add(directive);
    }

    /// Checks that a directive that configures the engine, of the `kind` given, comes before every section, every
    /// other setup directive and all code.
    private void requireBeforeEverythingElse(String kind, int lineNumber) {
        if (codeSeen || !sectionStarts.isEmpty() || !setupSteps.isEmpty()) {
            throw new TestScriptException("line " + lineNumber + ": a setup " + kind + " directive must come before "
                    + "every section, every other setup directive and all code");
        }
    }

    /// Splits the file into its module and snippet sections, and gives each the setup steps performed before it
    /// (README, "Setup directives").
    private List<Section> splitSections(String[] lines) {
        var regions = regions(lines);
        var setupByRegion = new ArrayList<List<SetupStep>>();
        regions.forEach(_ -> setupByRegion.add(new ArrayList<>()));
        for (var step : setupSteps) {
            setupByRegion.get(regionOfSetup(step, regions, lines)).add(step);
        }
        var sections = new ArrayList<Section>();
        var names = new HashSet<String>();
        for (var index = 0; index < regions.size(); index++) {
            var region = regions.get(index);
            var text = keepLines(lines, region.first(), region.last());
            var setup = setupByRegion.get(index);
            switch (region.start()) {
                case null -> {
                    // Lines before the first section that hold no code.
                    var misplaced = installTrapIn(region);
                    if (misplaced != null) {
                        throw new TestScriptException("line " + misplaced.commentLine() + ": an install trap must "
                                + "be expected inside a module section");
                    }
                }
                case ModuleStart module -> {
                    if (module.line() > 0) {
                        checkSectionName(module.line(), module.moduleName(), names);
                    }
                    sections.add(new ModuleSection(
                            module.moduleName(),
                            text,
                            setup,
                            installTrapIn(region),
                            inspectionsIn(region),
                            advancesIn(region)));
                }
                case SnippetStart snippet -> {
                    if (installTrapIn(region) != null) {
                        throw new TestScriptException("line " + snippet.line() + ": a snippet section cannot expect "
                                + "an install trap: a snippet is not installed");
                    }
                    sections.add(new SnippetSection(
                            snippet.expected(),
                            snippet.record(),
                            text,
                            setup,
                            inspectionsIn(region),
                            advancesIn(region),
                            snippet.module()));
                }
                case BatchStart batch -> {
                    if (installTrapIn(region) != null) {
                        throw new TestScriptException(
                                "line " + batch.line() + ": a " + batch.route().word()
                                        + " section cannot expect an install trap: its modules are not installed");
                    }
                    checkBatchName(batch);
                    sections.add(new BatchSection(
                            batch.route(),
                            batch.line(),
                            batch.moduleName(),
                            batch.removed(),
                            text,
                            setup,
                            batchErrorIn(region, batch)));
                }
            }
        }
        requireBatchErrorsInBatches(sections);
        requireInspectionsInSections(sections);
        requireAdvancesInSections(sections);
        return sections;
    }

    /// Returns the failure expected of the batch of `batch`'s `region`, if any: at most one, of its route.
    private @Nullable ExpectedBatchError batchErrorIn(Region region, BatchStart batch) {
        var errors = expectations.stream()
                .filter(ExpectedBatchError.class::isInstance)
                .map(ExpectedBatchError.class::cast)
                .filter(error -> error.commentLine() >= region.first() && error.commentLine() <= region.last())
                .toList();
        if (errors.size() > 1) {
            throw new TestScriptException("line " + errors.get(1).commentLine() + ": a section can expect at most "
                    + "one " + batch.route().word() + " error");
        }
        var error = errors.isEmpty() ? null : errors.getFirst();
        if (error != null && error.route() != batch.route()) {
            throw new TestScriptException(
                    "line " + error.commentLine() + ": a " + batch.route().word() + " section cannot expect a "
                            + error.route().word() + " error");
        }
        return error;
    }

    /// Checks that every expected reload or restore error is in a section of a batch.
    private void requireBatchErrorsInBatches(List<Section> sections) {
        var assigned = sections.stream()
                .filter(BatchSection.class::isInstance)
                .map(BatchSection.class::cast)
                .filter(section -> section.error() != null)
                .map(BatchSection::error)
                .toList();
        for (var expectation : expectations) {
            if (expectation instanceof ExpectedBatchError error && !assigned.contains(error)) {
                throw new TestScriptException("line " + error.commentLine() + ": an expected "
                        + error.route().word() + " error must be inside a "
                        + error.route().word() + " section");
            }
        }
    }

    private static void checkBatchName(BatchStart batch) {
        if (!ModuleNames.isValid(batch.moduleName())) {
            throw new TestScriptException(
                    "line " + batch.line() + ": '" + batch.moduleName() + "' is not a valid module name");
        }
    }

    /// Returns the inspections of `region`'s section, which the host performs after the section ran.
    private List<TestScript.Inspect> inspectionsIn(Region region) {
        return inspections.stream()
                .filter(inspect -> inspect.line() >= region.first() && inspect.line() <= region.last())
                .toList();
    }

    /// Returns the advances of `region`'s section, which the host performs after the section ran.
    private List<TestScript.Advance> advancesIn(Region region) {
        return advances.stream()
                .filter(advance -> advance.line() >= region.first() && advance.line() <= region.last())
                .toList();
    }

    /// Checks that every advance directive is inside a module or snippet section.
    private void requireAdvancesInSections(List<Section> sections) {
        var assigned = sections.stream()
                .flatMap(section -> switch (section) {
                    case ModuleSection module -> module.advances().stream();
                    case SnippetSection snippet -> snippet.advances().stream();
                    case BatchSection _ -> Stream.<TestScript.Advance>empty();
                })
                .toList();
        for (var advance : advances) {
            if (!assigned.contains(advance)) {
                throw new TestScriptException("line " + advance.line() + ": an advance directive must be inside a "
                        + "module or snippet section");
            }
        }
    }

    /// Checks that every inspect directive is inside a module or snippet section.
    private void requireInspectionsInSections(List<Section> sections) {
        var assigned = sections.stream()
                .flatMap(section -> switch (section) {
                    case ModuleSection module -> module.inspections().stream();
                    case SnippetSection snippet -> snippet.inspections().stream();
                    case BatchSection _ -> Stream.<TestScript.Inspect>empty();
                })
                .toList();
        for (var inspect : inspections) {
            if (!assigned.contains(inspect)) {
                throw new TestScriptException("line " + inspect.line() + ": an inspect directive must be inside a "
                        + "module or snippet section");
            }
        }
    }

    /// Returns the install trap expected in `region`, if any (milestone 6 plan, refinement 3).
    ///
    /// @throws TestScriptException if it expects several
    private @Nullable ExpectedInstallTrap installTrapIn(Region region) {
        var installTraps = expectations.stream()
                .filter(ExpectedInstallTrap.class::isInstance)
                .map(ExpectedInstallTrap.class::cast)
                .filter(trap -> trap.commentLine() >= region.first() && trap.commentLine() <= region.last())
                .toList();
        if (installTraps.size() > 1) {
            throw new TestScriptException("line " + installTraps.get(1).commentLine() + ": a section can expect at "
                    + "most one install trap");
        }
        return installTraps.isEmpty() ? null : installTraps.getFirst();
    }

    /// Returns the parts of the file: one per `// module:` or `// snippet:` line, holding the lines after it up to
    /// the next one, and before them the lines before the first, a module named after the file if they hold code.
    /// A file without section lines is one part, a module named after the file.
    private List<Region> regions(String[] lines) {
        var fileModule = new ModuleStart(0, defaultModuleName(sourceName));
        if (sectionStarts.isEmpty()) {
            return List.of(new Region(fileModule, 1, lines.length));
        }
        var regions = new ArrayList<Region>();
        var firstStart = sectionStarts.getFirst().line();
        var preamble = hasCode(lines, 1, firstStart - 1) ? fileModule : null;
        regions.add(new Region(preamble, 1, firstStart - 1));
        for (var index = 0; index < sectionStarts.size(); index++) {
            var start = sectionStarts.get(index);
            var lastLine = index + 1 < sectionStarts.size()
                    ? sectionStarts.get(index + 1).line() - 1
                    : lines.length;
            regions.add(new Region(start, start.line() + 1, lastLine));
        }
        return List.copyOf(regions);
    }

    /// Returns the index of the region whose section `step` is performed before: the section of its own region if
    /// no code of that region comes before it, or else the next section, when no code of its region comes after it
    /// (plan amendment 27).
    private static int regionOfSetup(SetupStep step, List<Region> regions, String[] lines) {
        var index = regions.size() - 1;
        while (regions.get(index).first() > step.line()) {
            index--;
        }
        var region = regions.get(index);
        var codeBefore = hasCode(lines, region.first(), step.line() - 1);
        var codeAfter = hasCode(lines, step.line() + 1, region.last());
        if (codeBefore && codeAfter) {
            throw new TestScriptException("line " + step.line() + ": a setup directive cannot be inside the code of "
                    + describe(region.start()) + "; put it before the section's code or between sections");
        }
        var target = codeAfter ? index : index + 1;
        while (target < regions.size() && regions.get(target).start() == null) {
            target++;
        }
        if (target == regions.size()) {
            throw new TestScriptException("line " + step.line() + ": no module follows the setup directive");
        }
        return target;
    }

    private static String describe(@Nullable SectionStart start) {
        return switch (start) {
            case ModuleStart module -> "module '" + module.moduleName() + "'";
            case SnippetStart snippet -> "the snippet of line " + snippet.line();
            case BatchStart batch -> "the " + batch.route().word() + " section of line " + batch.line();
            case null -> "the file";
        };
    }

    private static void checkSectionName(int line, String moduleName, Set<String> names) {
        if (!ModuleNames.isValid(moduleName)) {
            throw new TestScriptException("line " + line + ": '" + moduleName + "' is not a valid module name");
        }
        if (!names.add(moduleName)) {
            throw new TestScriptException("line " + line + ": duplicate module '" + moduleName + "'");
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

    /// The line that starts a section.
    private sealed interface SectionStart {

        /// Returns the line of the section's directive, or 0 for the module named after the file.
        int line();
    }

    private record ModuleStart(int line, String moduleName) implements SectionStart {}

    private record BatchStart(int line, TestScript.Route route, String moduleName, boolean removed)
            implements SectionStart {}

    private record SnippetStart(
            int line,
            @Nullable ExpectedResult expected,
            @Nullable Class<? extends Record> record,
            @Nullable String module)
            implements SectionStart {}

    /// A part of the file: a section, or the lines before the first section line.
    ///
    /// @param start what starts the section, or `null` for lines before the first section line that hold no code
    /// @param first its first line
    /// @param last its last line
    private record Region(@Nullable SectionStart start, int first, int last) {}
}
