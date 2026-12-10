package be.imgn.script.testsuite;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;

/// The host's choices that no test file can show, since they fail the file: its engine and its text form.
class StandardTestHostTest {

    @Test
    void filesWithoutClassDirectivesShareTheStandardEngine() {
        var directive = TestScriptParser.parse(
                        "area/own.script", "// setup: class Hero hide tag\nprint(1); // expect: 1")
                .classDirectives();

        assertThat(TestEngines.forDirectives(List.of())).isSameAs(TestEngines.standard());
        assertThat(TestEngines.forDirectives(directive))
                .isNotSameAs(TestEngines.standard())
                .isNotSameAs(TestEngines.forDirectives(directive));
    }

    /// `Triangle` is declared only on request: the standard engine leaves it out, and a class directive naming it,
    /// without options, declares it.
    @Test
    void aFixtureDeclaredOnRequestNeedsAClassDirective() {
        var program = "print(new Triangle(3).size()); // expect: 3";

        var standard = StandardTestHost.run(parse(program));
        var onRequest = StandardTestHost.run(parse("// setup: class Triangle\n" + program));

        assertThat(standard.diagnostics())
                .extracting(diagnostic -> diagnostic.message())
                .containsExactly("unknown type 'Triangle'");
        assertThat(onRequest.diagnostics()).isEmpty();
        assertThat(onRequest.output()).containsExactly("3");
    }

    @Test
    void aSnippetSectionCannotPrintAJavaObject() {
        var script = parse("""
                // setup: object hero = Hero("Aria")
                // snippet: any
                hero // expect: Hero""");

        assertThatThrownBy(() -> StandardTestHost.run(script))
                .isInstanceOf(TestScriptException.class)
                .hasMessage("a snippet section cannot print a Java object: it produced a "
                        + "be.imgn.script.testsuite.fixtures.Hero");
    }

    @Test
    void aSnippetSectionPrintsAString() {
        var script = parse("""
                // setup: object hero = Hero("Aria")
                // setup: function describe
                // snippet: any
                describe(hero) // expect: Hero Aria""");

        assertThat(StandardTestHost.run(script).output()).containsExactly("Hero Aria");
    }

    @Test
    void aClassDirectiveTheEngineRejectsFailsTheTest() {
        assertRejected("// setup: class Hero hide stamina\nprint(1); // expect: 1", "line 1: the engine rejected");
        assertRejected(
                "// setup: class Hero as Counter\nprint(1); // expect: 1",
                "the engine of the setup class directives cannot declare the fixture class Counter");
    }

    @Test
    void anObjectDirectiveTheVmRejectsFailsTheTestAtItsLine() {
        assertRejected(
                "// setup: seed 1\n// setup: object 1hero = Hero(\"Aria\")\nprint(1); // expect: 1",
                "line 2: the VM rejected the setup directive");
    }

    private static TestScript parse(String text) {
        return TestScriptParser.parse("area/sample.script", text);
    }

    private static void assertRejected(String text, String messagePart) {
        var script = parse(text);

        assertThatThrownBy(() -> StandardTestHost.run(script))
                .isInstanceOf(TestScriptException.class)
                .hasMessageContaining(messagePart);
    }
}
