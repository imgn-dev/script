package be.imgn.script.testsuite;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.Diagnostic;
import be.imgn.script.testsuite.Expectation.ExpectedDiagnostic;
import be.imgn.script.testsuite.Expectation.ExpectedOutput;
import be.imgn.script.testsuite.Expectation.ExpectedTrap;
import org.junit.jupiter.api.Test;

class TestScriptParserTest {

    @Test
    void readsOutputExpectations() {
        var script = parse("print(1); // expect: 1\n// expect:\nprint(2); //   expect:   spaced  ");

        assertThat(script.expectedOutput())
                .containsExactly(
                        new ExpectedOutput(1, "1"), new ExpectedOutput(2, ""), new ExpectedOutput(3, "  spaced"));
    }

    @Test
    void decodesEscapedOutput() {
        var script = parse("print(1); // expect escaped: a\\tb\\u{20}");

        assertThat(script.expectedOutput()).containsExactly(new ExpectedOutput(1, "a\tb "));
    }

    @Test
    void readsDiagnosticsWithAndWithoutPosition() {
        var script = parse("x; // expect error E0201: unknown name 'x'\n// expect warning W0001 at 3:7: a warning");

        assertThat(script.expectedDiagnostics())
                .containsExactly(
                        new ExpectedDiagnostic(1, Diagnostic.Severity.ERROR, "E0201", "unknown name 'x'", 1, 0),
                        new ExpectedDiagnostic(2, Diagnostic.Severity.WARNING, "W0001", "a warning", 3, 7));
    }

    @Test
    void readsATrap() {
        var script = parse("print(1 / 0); // expect trap: integer division by zero");

        assertThat(script.expectedTrap()).contains(new ExpectedTrap(1, "integer division by zero"));
    }

    @Test
    void ordinaryCommentsAreNotDirectives() {
        var script = parse("// expected value comes later\n// modules are loaded in order\nprint(1); // expect: 1");

        assertThat(script.expectations()).hasSize(1);
    }

    @Test
    void malformedDirectivesFailTheTest() {
        assertFails("print(1); // expect 1", "malformed directive");
        assertFails("print(1); // expect error: no code", "malformed directive");
        assertFails("print(1); // expect error W0001: wrong severity", "does not match the severity 'error'");
        assertFails("print(1); // expect trap integer division by zero", "malformed directive");
        assertFails("print(1); // expect escaped: \\q", "malformed escape");
    }

    @Test
    void aTestWithoutExpectationsFails() {
        assertFails("print(1);", "test has no expectations");
    }

    @Test
    void setupDirectivesDoNotExistYet() {
        assertFails("// setup: anything\nprint(1); // expect: 1", "no setup directive exists yet");
    }

    @Test
    void trapRulesAreEnforced() {
        assertFails(
                "x; // expect error E0201: unknown name 'x'\nprint(1 / 0); // expect trap: integer division by zero",
                "cannot expect a trap");
        assertFails("print(1 / 0); // expect trap: a\nprint(1 / 0); // expect trap: b", "at most one trap");
        assertFails("print(1 / 0); // expect trap: a\nprint(1); // expect: 1", "nothing can be printed after");
    }

    @Test
    void outputCannotBeExpectedAfterTheFirstError() {
        assertFails("x; // expect error E0201: unknown name 'x'\nprint(1); // expect: 1", "no output can be expected");
    }

    @Test
    void splitsModuleSectionsKeepingLineNumbers() {
        var script = parse("// module: first\nprint(1); // expect: 1\n// module: second\nprint(2); // expect: 2");

        assertThat(script.sections())
                .extracting(TestScript.ModuleSection::moduleName)
                .containsExactly("first", "second");
        assertThat(script.sections().get(1).text().split("\n", -1)[3]).startsWith("print(2);");
        assertThat(script.sections().get(1).text().split("\n", -1)[1]).isEmpty();
    }

    @Test
    void aPreambleOfCommentsIsNotAModule() {
        var script = parse("// A preamble.\n\n// module: only\nprint(1); // expect: 1");

        assertThat(script.sections())
                .extracting(TestScript.ModuleSection::moduleName)
                .containsExactly("only");
    }

    @Test
    void sectionNamesMustBeValidAndUnique() {
        assertFails("// module: 2bad\nprint(1); // expect: 1", "is not a valid module name");
        assertFails("// module: same\nprint(1); // expect: 1\n// module: same\nprint(2);", "duplicate module");
        assertFails("print(1); // module: inline\n// expect: 1", "alone on its line");
    }

    @Test
    void fileNamesMustBeModuleNames() {
        assertThatThrownBy(() -> TestScriptParser.parse("area/division-by-zero.script", "print(1); // expect: 1"))
                .isInstanceOf(TestScriptException.class)
                .hasMessageContaining("must be a valid module name");
        assertThatThrownBy(() -> TestScriptParser.parse("area/match.script", "print(1); // expect: 1"))
                .isInstanceOf(TestScriptException.class);
    }

    @Test
    void carriageReturnsAreNormalised() {
        var script = parse("print(1); // expect: 1\r\nprint(2); // expect: 2\r\n");

        assertThat(script.expectedOutput()).extracting(ExpectedOutput::text).containsExactly("1", "2");
    }

    private static TestScript parse(String text) {
        return TestScriptParser.parse("area/sample.script", text);
    }

    private static void assertFails(String text, String messagePart) {
        assertThatThrownBy(() -> parse(text))
                .isInstanceOf(TestScriptException.class)
                .hasMessageContaining(messagePart);
    }
}
