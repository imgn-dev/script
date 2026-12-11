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

    private static final String CYCLE_OF_A_AND_B =
            "modules 'a' and 'b' import each other: a imports b, b imports a; move what both need into another module";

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

    /// An installation that traps as its section expects is recorded and the file goes on with the next section
    /// (milestone 6 plan, refinement 3); one that does not trap, or traps elsewhere, is a mismatch.
    @Test
    void anExpectedInstallTrapLetsTheFileGoOn() {
        var script = parse("""
                // module: failing
                print(1 / 0); // expect install trap: integer division by zero
                // module: after
                print(2); // expect: 2
                """);

        var outcome = StandardTestHost.run(script);

        assertThat(outcome.installTraps()).map(Outcome.InstallTrap::moduleName).containsExactly("failing");
        assertThat(outcome.output()).containsExactly("2");
        assertThat(outcome.trap()).isNull();
        assertThat(OutcomeComparison.mismatches(script, outcome)).isEmpty();
    }

    /// Under `// setup: load together`, the module sections load as one batch, in dependency order, whatever
    /// their order in the file (milestone 6 design 6.4, 13).
    @Test
    void sectionsLoadedTogetherLoadInDependencyOrder() {
        var script = parse("""
                // setup: load together
                // module: top
                import middle;
                print("top ${middle.value()}");
                // module: middle
                import bottom;
                export fn value() -> i32 { return bottom.base + 1; }
                print("middle");
                // module: bottom
                export const base = 1;
                print("bottom");
                // expect: bottom
                // expect: middle
                // expect: top 2
                """);

        var outcome = StandardTestHost.run(script);

        assertThat(outcome.output()).containsExactly("bottom", "middle", "top 2");
        assertThat(OutcomeComparison.mismatches(script, outcome)).isEmpty();
    }

    /// An install trap in a batch ends it (milestone 6 plan, refinement 3): the trapping module and those after
    /// it are not installed, and the file goes on with its next snippet section, whose output is checked.
    @Test
    void anInstallTrapEndsTheBatchAndTheFileGoesOnWithItsSnippets() {
        var script = parse("""
                // setup: load together
                // module: first
                print("first");
                // module: second
                print(1 / 0); // expect install trap: integer division by zero
                // module: third
                print("third");
                // snippet: i32
                40 + 2
                // expect: first
                // expect: 42
                """);

        var outcome = StandardTestHost.run(script);

        assertThat(outcome.installTraps()).map(Outcome.InstallTrap::moduleName).containsExactly("second");
        assertThat(outcome.output()).containsExactly("first", "42");
        assertThat(outcome.trap()).isNull();
        assertThat(OutcomeComparison.mismatches(script, outcome)).isEmpty();
    }

    @Test
    void aBatchWithACycleReportsItAndRunsNothing() {
        var script = parse("""
                // setup: load together
                // module: a
                import b; // expect error E0304: %1$s
                // module: b
                import a; // expect error E0304: %1$s
                // module: c
                print(1);
                """.formatted(CYCLE_OF_A_AND_B));

        var outcome = StandardTestHost.run(script);

        assertThat(outcome.output()).isEmpty();
        assertThat(OutcomeComparison.mismatches(script, outcome)).isEmpty();
    }

    @Test
    void anInstallTrapThatDoesNotHappenAsExpectedIsAMismatch() {
        var installing = parse("// module: m\nprint(1); // expect install trap: integer division by zero");
        var elsewhere = parse(
                "// module: m\nprint(1);\nprint(1 / 0);\nprint(2); // expect install trap: integer division by zero");

        assertThat(OutcomeComparison.mismatches(installing, StandardTestHost.run(installing)))
                .contains("expected install trap at line 2: integer division by zero, but module 'm' did not trap");
        assertThat(OutcomeComparison.mismatches(elsewhere, StandardTestHost.run(elsewhere)))
                .contains("expected install trap at line 4: integer division by zero, but it trapped at line"
                        + " 3: integer division by zero");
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
