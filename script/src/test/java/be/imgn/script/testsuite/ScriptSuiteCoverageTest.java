package be.imgn.script.testsuite;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Diagnostic;
import be.imgn.script.Mismatch;
import be.imgn.script.TrapKind;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.save.evolution.Answer;
import java.lang.reflect.RecordComponent;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/// Guards the suite itself: it must exist, and it must test every diagnostic, every kind of trap, every kind of
/// mismatch on every route it occurs on and every kind of resolution, with the diagnostics documented in
/// `docs/DIAGNOSTICS.md` (brief, "The script test suite").
class ScriptSuiteCoverageTest {

    private static final Pattern EXPECTED_CODE = Pattern.compile("//\\s*expect (?:error|warning) ([EW]\\d{4})");
    private static final Pattern EXPECTED_TRAP = Pattern.compile("//\\s*expect trap: (.+)");

    /// The limit a limit trap's message ends with, such as ` (limit 5000 steps)`, or ` (limit 2)` for a count.
    private static final Pattern LIMIT_SUFFIX = Pattern.compile(" \\(limit \\d+( \\w+)?\\)$");

    /// The exception a `java exception` trap's message ends with, such as `: java.io.IOException: a failure`.
    private static final Pattern CAUSE_SUFFIX = Pattern.compile("(?<=^java exception): .+$");

    private static final Pattern DOCUMENTED_CODE = Pattern.compile("^### ([EW]\\d{4})", Pattern.MULTILINE);

    /// A code's heading with its title, `### E0201: unknown name`.
    private static final Pattern TITLED_CODE = Pattern.compile("^### ([EW]\\d{4}): (.+)$", Pattern.MULTILINE);

    /// The heading of the section of `docs/DIAGNOSTICS.md` that lists the warnings, after every error.
    private static final String WARNINGS_HEADING = "\n## Warnings\n";

    /// The section of `docs/DIAGNOSTICS.md` that lists the codes no longer reported, which need no script test.
    private static final String RETIRED_CODES_HEADING = "\n## Retired codes\n";

    /// Diagnostics whose script would be tens of kilobytes or more (a string over 65535 bytes, a statement over 64 KiB
    /// of code). They are tested by `CompilerLimitsTest` with generated sources instead.
    private static final Set<String> CODES_TESTED_FROM_JAVA = Set.of("E0209");

    private static final Pattern EXPECTED_MIGRATION = Pattern.compile("^//\\s*expect: migration: (.+)$");
    private static final Pattern MIGRATION_ANSWER = Pattern.compile("^//\\s*setup: migration (.+)$", Pattern.MULTILINE);
    private static final Pattern UNRESOLVED_FAILURE = Pattern.compile(
            "^//\\s*expect (?:reload|restore) error: the save does not match the current code", Pattern.MULTILINE);

    /// The kinds of mismatch only a restore of changed code meets: a reload keeps the modules it does not name,
    /// the host's variables and the engine.
    private static final Set<Class<?>> RESTORE_ONLY = Set.of(
            Mismatch.ModuleMissing.class,
            Mismatch.HostVariableMissing.class,
            Mismatch.HostVariableTypeChanged.class,
            Mismatch.EventMissing.class,
            Mismatch.CodecMissing.class,
            Mismatch.EnumConstantMissing.class,
            Mismatch.HostArrayMismatch.class);

    /// Stands for a `String` component in the description of a mismatch made to learn the description's form.
    private static final String SENTINEL = "\u0001";

    @Test
    void everyDirectoryOfTheSuiteHoldsTests() {
        var directories = SuiteFiles.childrenOf(SuiteFiles.suiteRoot()).stream()
                .filter(Files::isDirectory)
                .toList();

        assertThat(directories).isNotEmpty();
        for (var directory : directories) {
            assertThat(SuiteFiles.childrenOf(directory))
                    .as("tests in " + directory.getFileName())
                    .isNotEmpty();
        }
    }

    @Test
    void everyDiagnosticCodeHasAScriptTest() {
        var testedCodes = new HashSet<String>();
        for (var file : SuiteFiles.scriptFiles()) {
            var matcher = EXPECTED_CODE.matcher(SuiteFiles.read(file));
            while (matcher.find()) {
                testedCodes.add(matcher.group(1));
            }
        }

        testedCodes.addAll(CODES_TESTED_FROM_JAVA);

        assertThat(testedCodes).containsExactlyInAnyOrderElementsOf(allCodes());
    }

    @Test
    void everyDiagnosticCodeIsDocumented() {
        assertThat(documentedCodes(activeSection())).containsExactlyInAnyOrderElementsOf(allCodes());
    }

    /// The public list of codes is the page's, in order, with the titles of its headings (`### E0201: unknown
    /// name`), each warning in the warnings' section and each error before it.
    @Test
    void thePublicListOfCodesIsTheDocumentedOne() {
        var active = activeSection();
        var warnings = active.indexOf(WARNINGS_HEADING);
        var documented = TITLED_CODE
                .matcher(active)
                .results()
                .map(result -> new Diagnostic.Code(
                        result.group(1),
                        result.start() > warnings ? Diagnostic.Severity.WARNING : Diagnostic.Severity.ERROR,
                        result.group(2)))
                .toList();

        assertThat(warnings).isPositive();
        assertThat(Diagnostic.codes()).isEqualTo(documented);
    }

    /// The public list holds every code the compiler can report, each once, with its severity, in increasing order.
    @Test
    void thePublicListOfCodesHoldsEveryCodeTheCompilerReports() {
        var codes = Diagnostic.codes();

        assertThat(codes).extracting(Diagnostic.Code::code).containsExactlyInAnyOrderElementsOf(allCodes());
        assertThat(codes).extracting(Diagnostic.Code::code).isSorted().doesNotHaveDuplicates();
        assertThat(codes)
                .allSatisfy(code -> assertThat(code.severity())
                        .isEqualTo(
                                code.code().startsWith("W") ? Diagnostic.Severity.WARNING : Diagnostic.Severity.ERROR));
        assertThat(Arrays.stream(DiagnosticCode.values())
                        .map(code -> new Diagnostic.Code(code.code(), code.severity(), code.title()))
                        .toList())
                .containsExactlyInAnyOrderElementsOf(codes);
    }

    /// A retired code is listed in its own section of the page and is never reported again.
    @Test
    void retiredCodesAreNoLongerDefined() {
        var retiredCodes = documentedCodes(retiredSection());

        assertThat(retiredCodes).isNotEmpty().doesNotContainAnyElementsOf(allCodes());
    }

    @Test
    void everyKindOfTrapHasAScriptTest() {
        var testedTraps = new HashSet<String>();
        for (var file : SuiteFiles.scriptFiles()) {
            var matcher = EXPECTED_TRAP.matcher(SuiteFiles.read(file));
            while (matcher.find()) {
                // A limit trap's message ends with the limit (milestone 8 design TR1), after its kind's description;
                // a Java exception's ends with the exception (design 5.19).
                var description = LIMIT_SUFFIX.matcher(matcher.group(1).strip()).replaceFirst("");
                testedTraps.add(CAUSE_SUFFIX.matcher(description).replaceFirst(""));
            }
        }

        var allTraps =
                Arrays.stream(TrapKind.values()).map(TrapKind::description).collect(Collectors.toSet());
        assertThat(testedTraps).containsAll(allTraps);
    }

    /// The README lists the fixture classes, each in a table row of its own (milestone 3 design 13.1).
    @Test
    void everyFixtureClassIsListedInTheReadme() {
        var readme = SuiteFiles.read(SuiteFiles.suiteRoot().resolve(SuiteFiles.README));

        for (var fixture : FixtureClasses.byName().keySet()) {
            assertThat(readme).as("README row of " + fixture).contains("\n| `" + fixture + "`");
        }
    }

    /// Every kind of [Mismatch] has a script that shows its description (`// expect: migration: ...`) in a
    /// batch of every route it can occur on (milestone 7 design 16.6): a restore of changed code meets them
    /// all, a reload all but those of [#RESTORE_ONLY]. A kind added later fails here until a script shows it.
    /// Each description a script expects is of exactly one kind, so that no kind is counted for another's text.
    @Test
    void everyKindOfMismatchHasAScriptOnEveryRouteItOccursOn() {
        var patterns = mismatchPatterns();
        var shown = new HashSet<String>();
        for (var file : SuiteFiles.scriptFiles()) {
            TestScript.@Nullable Route route = null;
            for (var line : SuiteFiles.read(file).lines().toList()) {
                route = routeAfter(line, route);
                var expected = EXPECTED_MIGRATION.matcher(line);
                if (route == null || !expected.matches()) {
                    continue;
                }
                var kinds = kindsDescribing(expected.group(1), patterns);
                assertThat(kinds)
                        .as(file.getFileName() + ": the kind of " + expected.group(1))
                        .hasSize(1);
                shown.add(kinds.getFirst() + " on " + route.word());
            }
        }

        var required = new HashSet<String>();
        for (var kind : Mismatch.class.getPermittedSubclasses()) {
            required.add(kind.getSimpleName() + " on " + TestScript.Route.RESTORE.word());
            if (!RESTORE_ONLY.contains(kind)) {
                required.add(kind.getSimpleName() + " on " + TestScript.Route.RELOAD.word());
            }
        }
        assertThat(shown).containsAll(required);
    }

    /// Every kind of answer a [be.imgn.script.Resolution] gives has a script that answers a mismatch so, through
    /// `// setup: migration`; `fail`, the answer of a mismatch no directive names, by a batch that expects the
    /// failure it causes. A kind added later fails here until a script gives it.
    @Test
    void everyKindOfResolutionHasAScript() {
        var given = EnumSet.noneOf(Answer.Kind.class);
        for (var file : SuiteFiles.scriptFiles()) {
            var text = SuiteFiles.read(file);
            var answers = MIGRATION_ANSWER.matcher(text);
            while (answers.find()) {
                var resolution =
                        MigrationAnswerParser.parse(answers.group(1).strip(), 0).resolution();
                given.add(ApiAccess.factory().answerOf(resolution).kind());
            }
            if (UNRESOLVED_FAILURE.matcher(text).find()) {
                given.add(Answer.Kind.FAIL);
            }
        }

        assertThat(given).containsExactlyInAnyOrder(Answer.Kind.values());
    }

    /// Returns the route of the batch a line after `line` is in, given `route`, that of `line`'s: a batch
    /// directive starts one, a module or snippet directive ends it.
    private static TestScript.@Nullable Route routeAfter(String line, TestScript.@Nullable Route route) {
        if (line.startsWith("// reload: ")) {
            return TestScript.Route.RELOAD;
        }
        if (line.startsWith("// restore: ")) {
            return TestScript.Route.RESTORE;
        }
        return line.startsWith("// module: ") || line.startsWith("// snippet: ") ? null : route;
    }

    private static List<String> kindsDescribing(String description, Map<String, List<Pattern>> patterns) {
        var kinds = new ArrayList<String>();
        patterns.forEach((kind, kindPatterns) -> {
            if (kindPatterns.stream()
                    .anyMatch(pattern -> pattern.matcher(description).matches())) {
                kinds.add(kind);
            }
        });
        return kinds;
    }

    /// Returns, for each kind of mismatch by name, the patterns of its descriptions: one per value of its
    /// `boolean` components, with any text in place of its `String` components.
    private static Map<String, List<Pattern>> mismatchPatterns() {
        var patterns = new TreeMap<String, List<Pattern>>();
        for (var kind : Mismatch.class.getPermittedSubclasses()) {
            var components = kind.getRecordComponents();
            var kindPatterns = new ArrayList<Pattern>();
            for (var flag : List.of(false, true)) {
                var arguments = new Object[components.length];
                for (var index = 0; index < components.length; index++) {
                    var type = components[index].getType();
                    arguments[index] =
                            type == String.class ? SENTINEL + index + SENTINEL : type == boolean.class ? flag : null;
                }
                kindPatterns.add(patternOf(describe(kind, components, arguments)));
            }
            patterns.put(kind.getSimpleName(), kindPatterns);
        }
        return patterns;
    }

    private static String describe(Class<?> kind, RecordComponent[] components, @Nullable Object[] arguments) {
        var types = Arrays.stream(components).map(RecordComponent::getType).toArray(Class<?>[]::new);
        try {
            return ((Mismatch) kind.getDeclaredConstructor(types).newInstance(arguments)).description();
        } catch (ReflectiveOperationException failure) {
            throw new LinkageError("cannot make a " + kind.getSimpleName(), failure);
        }
    }

    /// Returns the pattern of `description`, the description of a mismatch made of sentinels: its text, with any
    /// text in place of each sentinel, but a quote in place of one between quotes, a name, so that the shorter
    /// descriptions do not match the longer ones.
    private static Pattern patternOf(String description) {
        var pattern = new StringBuilder();
        var parts = description.split(SENTINEL + "\\d+" + SENTINEL, -1);
        for (var index = 0; index < parts.length; index++) {
            if (index > 0) {
                var quoted = parts[index - 1].endsWith("'") && parts[index].startsWith("'");
                pattern.append(quoted ? "[^']+" : ".+");
            }
            pattern.append(Pattern.quote(parts[index]));
        }
        return Pattern.compile(pattern.toString());
    }

    private static Set<String> documentedCodes(String documentation) {
        return DOCUMENTED_CODE
                .matcher(documentation)
                .results()
                .map(result -> result.group(1))
                .collect(Collectors.toSet());
    }

    private static String activeSection() {
        var documentation = diagnosticsPage();
        var retired = documentation.indexOf(RETIRED_CODES_HEADING);
        return retired < 0 ? documentation : documentation.substring(0, retired);
    }

    private static String retiredSection() {
        var documentation = diagnosticsPage();
        var retired = documentation.indexOf(RETIRED_CODES_HEADING);
        return retired < 0 ? "" : documentation.substring(retired);
    }

    private static String diagnosticsPage() {
        return SuiteFiles.read(SuiteFiles.docsRoot().resolve("DIAGNOSTICS.md"));
    }

    private static Set<String> allCodes() {
        return Arrays.stream(DiagnosticCode.values()).map(DiagnosticCode::code).collect(Collectors.toSet());
    }
}
