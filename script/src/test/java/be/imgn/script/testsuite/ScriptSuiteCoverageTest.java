package be.imgn.script.testsuite;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.TrapKind;
import be.imgn.script.internal.diagnostics.DiagnosticCode;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/// Guards the suite itself: it must exist, and it must test every diagnostic and every kind of trap, with the
/// diagnostics documented in `docs/DIAGNOSTICS.md` (brief, "The script test suite").
class ScriptSuiteCoverageTest {

    private static final Pattern EXPECTED_CODE = Pattern.compile("//\\s*expect (?:error|warning) ([EW]\\d{4})");
    private static final Pattern EXPECTED_TRAP = Pattern.compile("//\\s*expect trap: (.+)");
    private static final Pattern DOCUMENTED_CODE = Pattern.compile("^### ([EW]\\d{4})", Pattern.MULTILINE);

    /// The section of `docs/DIAGNOSTICS.md` that lists the codes no longer reported, which need no script test.
    private static final String RETIRED_CODES_HEADING = "\n## Retired codes\n";

    /// Diagnostics whose script would be tens of kilobytes or more (a string over 65535 bytes, a statement over 64 KiB
    /// of code). They are tested by `CompilerLimitsTest` with generated sources instead.
    private static final Set<String> CODES_TESTED_FROM_JAVA = Set.of("E0209");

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
                testedTraps.add(matcher.group(1).strip());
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
