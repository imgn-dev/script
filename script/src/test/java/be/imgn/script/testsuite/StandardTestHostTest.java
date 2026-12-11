package be.imgn.script.testsuite;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.Engine;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.semantics.BuiltinStructs;
import be.imgn.script.testsuite.fixtures.AltPosition;
import be.imgn.script.testsuite.fixtures.Position;
import java.util.List;
import org.junit.jupiter.api.Test;

/// The host's choices that no test file can show, since they fail the file: its engine and its text form.
class StandardTestHostTest {

    @Test
    void filesWithoutClassDirectivesShareTheStandardEngine() {
        var directive = TestScriptParser.parse(
                        "area/own.script", "// setup: class Hero hide tag\nprint(1); // expect: 1")
                .classDirectives();

        assertThat(TestEngines.forDirectives(List.of(), List.of(), List.of())).isSameAs(TestEngines.standard());
        assertThat(TestEngines.forDirectives(directive, List.of(), List.of()))
                .isNotSameAs(TestEngines.standard())
                .isNotSameAs(TestEngines.forDirectives(directive, List.of(), List.of()));
    }

    /// A struct directive gives the file an engine of its own, which declares the record it names after the others:
    /// mapped again, `Position` comes after `AltPosition`, which so becomes the primary record of `vec3`.
    @Test
    void aStructDirectiveDeclaresItsRecordAfterTheOthers() {
        var directives = TestScriptParser.parse(
                        "area/own.script", "// setup: record Position as vec3\nprint(1); // expect: 1")
                .structDirectives();

        var engine = TestEngines.forDirectives(List.of(), directives, List.of());

        assertThat(engine).isNotSameAs(TestEngines.standard());
        assertThat(primaryRecordOfVec3(TestEngines.standard())).isEqualTo(Position.class);
        assertThat(primaryRecordOfVec3(engine)).isEqualTo(AltPosition.class);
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

    /// A record prints as its simple name and its components (plan refinement 10), but not one with a component of
    /// a class type, which `print` rejects.
    @Test
    void aSnippetSectionPrintsARecordWithoutAClassComponent() {
        var stats = parse("""
                // snippet: Stats
                Stats { hp: 10, mana: 5 } // expect: Stats(10, 5)""");
        var placement = parse("""
                // snippet: Placement
                Placement { label: "gate", at: vec3(1.0, 2.0, 3.0), owner: null, target: None } // expect: gate""");

        assertThat(StandardTestHost.run(stats).output()).containsExactly("Stats(10, 5)");
        assertThatThrownBy(() -> StandardTestHost.run(placement))
                .isInstanceOf(TestScriptException.class)
                .hasMessage("a snippet section cannot print the record Placement: its component 'owner' is of the "
                        + "class be.imgn.script.testsuite.fixtures.Hero");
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

    private static Class<?> primaryRecordOfVec3(Engine engine) {
        return ApiAccess.factory()
                .runtimeOf(engine.newVm(_ -> {}))
                .globals()
                .scope()
                .javaClasses()
                .structRecords()
                .primaryRecord(BuiltinStructs.VEC3)
                .orElseThrow()
                .record();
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
