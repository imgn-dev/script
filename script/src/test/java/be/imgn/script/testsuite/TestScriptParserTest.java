package be.imgn.script.testsuite;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.Diagnostic;
import be.imgn.script.ScriptType;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.ExpectedResult;
import be.imgn.script.testsuite.Expectation.ExpectedDiagnostic;
import be.imgn.script.testsuite.Expectation.ExpectedOutput;
import be.imgn.script.testsuite.Expectation.ExpectedTrap;
import java.util.List;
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
    void readsSetupDirectivesOfEachKindAndType() {
        var script = parse("""
                // setup: variable gold: i32 = -2147483648
                // setup: readonly character.current.speed: f32 = -1.5
                // setup: constant debug: bool = true
                // setup: variable title: string = "a\\tb"
                print(1); // expect: 1""");

        assertThat(script.sections().getFirst().setup())
                .containsExactly(
                        new SetupStep.DefineVariable(1, "gold", ScriptType.I32, Integer.MIN_VALUE, false),
                        new SetupStep.DefineVariable(2, "character.current.speed", ScriptType.F32, -1.5f, true),
                        new SetupStep.DefineConstant(3, "debug", ScriptType.BOOL, true),
                        new SetupStep.DefineVariable(4, "title", ScriptType.STRING, "a\tb", false));
    }

    @Test
    void readsSeedSetupDirectives() {
        var script = parse("""
                // setup: seed 42
                // setup: seed -9223372036854775808
                print(1); // expect: 1""");

        assertThat(script.sections().getFirst().setup())
                .containsExactly(new SetupStep.Seed(1, 42), new SetupStep.Seed(2, Long.MIN_VALUE));
    }

    @Test
    void malformedSeedSetupDirectivesFail() {
        assertFails("// setup: seed\nprint(1); // expect: 1", "malformed setup directive");
        assertFails("// setup: seed 1.5\nprint(1); // expect: 1", "malformed setup directive");
        assertFails("// setup: seed 0x10\nprint(1); // expect: 1", "malformed setup directive");
        assertFails(
                "// setup: seed 9223372036854775808\nprint(1); // expect: 1",
                "line 1: the seed 9223372036854775808 is not a 64-bit integer");
    }

    @Test
    void readsFunctionSetupDirectivesWithAndWithoutAPath() {
        var script = parse("""
                // setup: function add
                // setup: function greet as people.greet
                print(1); // expect: 1""");

        assertThat(script.sections().getFirst().setup())
                .containsExactly(
                        new SetupStep.DefineFunction(1, "add", "add"),
                        new SetupStep.DefineFunction(2, "greet", "people.greet"));
    }

    @Test
    void functionSetupDirectivesNameAFixture() {
        assertFails("// setup: function roll\nprint(1); // expect: 1", "line 1: unknown fixture function 'roll'");
        assertFails("// setup: function add as\nprint(1); // expect: 1", "malformed setup directive");
        assertFails("// setup: function add as a b\nprint(1); // expect: 1", "malformed setup directive");
    }

    @Test
    void malformedSetupDirectivesFailTheTest() {
        assertFails("// setup: anything\nprint(1); // expect: 1", "malformed setup directive");
        assertFails("// setup: variable gold i32 = 1\nprint(1); // expect: 1", "malformed setup directive");
        assertFails("// setup: variable gold: int = 1\nprint(1); // expect: 1", "unknown type 'int'");
        assertFails("// setup: variable gold: i32 = 1.5\nprint(1); // expect: 1", "not a literal of type 'i32'");
        assertFails("// setup: variable gold: i32 = 2147483648\nprint(1); // expect: 1", "not a literal");
        assertFails("// setup: variable gold: i32 = 1 + 1\nprint(1); // expect: 1", "not a literal");
        assertFails("// setup: variable ready: bool = -true\nprint(1); // expect: 1", "not a literal");
        assertFails("// setup: variable name: string = \"open\nprint(1); // expect: 1", "not a literal");
        assertFails("print(1); // setup: variable gold: i32 = 1\n// expect: 1", "alone on its line");
    }

    @Test
    void setupStepsGoToTheModuleThatFollowsThem() {
        var script = parse("""
                // setup: variable a: i32 = 1
                // module: first
                // setup: variable b: i32 = 2
                print(1); // expect: 1
                // setup: variable c: i32 = 3
                // module: second
                print(2); // expect: 2""");

        assertThat(script.sections())
                .extracting(section -> section.setup().stream()
                        .map(step -> ((SetupStep.DefineVariable) step).path())
                        .toList())
                .containsExactly(List.of("a", "b"), List.of("c"));
    }

    @Test
    void aSetupDirectiveAtTheEndOfASectionGoesToTheNextModule() {
        var script = parse("""
                // module: first
                print(1); // expect: 1
                // setup: variable c: i32 = 3
                // module: second
                print(2); // expect: 2""");

        assertThat(script.sections().get(0).setup()).isEmpty();
        assertThat(script.sections().get(1).setup()).hasSize(1);
    }

    @Test
    void setupDirectivesCannotBeInsideAModulesCode() {
        assertFails(
                "print(1); // expect: 1\n// setup: variable a: i32 = 1\nprint(2); // expect: 2",
                "line 2: a setup directive cannot be inside the code of module 'sample'");
        assertFails(
                "// module: first\nprint(1); // expect: 1\n// setup: variable a: i32 = 1\nprint(2); // expect: 2",
                "cannot be inside the code of module 'first'");
        assertFails("print(1); // expect: 1\n// setup: variable a: i32 = 1", "no module follows the setup directive");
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
                .extracting(section -> ((TestScript.ModuleSection) section).moduleName())
                .containsExactly("first", "second");
        assertThat(script.sections().get(1).text().split("\n", -1)[3]).startsWith("print(2);");
        assertThat(script.sections().get(1).text().split("\n", -1)[1]).isEmpty();
    }

    @Test
    void splitsSnippetSectionsWithTheirResultTypes() {
        var script = parse("""
                print(0); // expect: 0
                // snippet: i32
                1 // expect: 1
                // setup: variable a: i32 = 1
                // snippet: any
                a // expect: 1
                // snippet: void
                print(2); // expect: 2""");

        assertThat(script.sections()).hasSize(4);
        assertThat(script.sections().getFirst()).isInstanceOf(TestScript.ModuleSection.class);
        assertThat(script.sections().subList(1, 4))
                .extracting(section -> ((TestScript.SnippetSection) section).expected())
                .containsExactly(
                        ExpectedResult.of(BuiltinType.I32), ExpectedResult.ANY, ExpectedResult.of(BuiltinType.UNIT));
        assertThat(script.sections().get(2).setup()).hasSize(1);
        assertThat(script.sections().get(1).text().split("\n", -1)[2]).startsWith("1 //");
        assertThat(script.sections().get(1).text().split("\n", -1)[0]).isEmpty();
    }

    @Test
    void snippetDirectivesMustNameAResultType() {
        assertFails("// snippet: i64\n1 // expect: 1", "a snippet directive is '// snippet: TYPE'");
        assertFails("// snippet:\n1 // expect: 1", "a snippet directive is '// snippet: TYPE'");
        assertFails("1 // snippet: i32\n// expect: 1", "alone on its line");
    }

    @Test
    void setupDirectivesCannotBeInsideASnippetsCode() {
        assertFails(
                "// snippet: void\nprint(1); // expect: 1\n// setup: variable a: i32 = 1\nprint(2); // expect: 2",
                "cannot be inside the code of the snippet of line 1");
    }

    @Test
    void aPreambleOfCommentsIsNotAModule() {
        var script = parse("// A preamble.\n\n// module: only\nprint(1); // expect: 1");

        assertThat(script.sections())
                .extracting(section -> ((TestScript.ModuleSection) section).moduleName())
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
