package be.imgn.script.testsuite;

import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.Diagnostic;
import be.imgn.script.Engine;
import be.imgn.script.Mismatch;
import be.imgn.script.Resolution;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.save.evolution.Answer;
import be.imgn.script.internal.semantics.BuiltinStructs;
import be.imgn.script.testsuite.fixtures.AltPosition;
import be.imgn.script.testsuite.fixtures.Direction;
import be.imgn.script.testsuite.fixtures.Lever;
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

    /// `// setup: save and restore` continues the file in a restored VM, with the module variables, the generator
    /// and the same fixture instances (milestone 7 design 16.6, S14): the object directive's counter is the one
    /// the first VM changed, and the module holding it is installed only once.
    @Test
    void aSaveAndRestoreContinuesInTheRestoredVm() {
        var script = parse("""
                // setup: seed 7
                // setup: object counter = Counter(1)
                // module: a
                export var held = [counter];
                export var draws = 0;
                counter.increment();
                draws = random.range(0, 1000);
                print("installed");
                // setup: save and restore
                // module: b
                import a;
                a.held[0].increment();
                print("${a.held[0] == counter} ${counter.get()} ${a.held.length}");
                print(random.range(0, 1000) == a.draws); // expect: false""");

        var outcome = StandardTestHost.run(script);

        assertThat(outcome.output()).containsExactly("installed", "true 3 1", "false");
        assertThat(outcome.roundTripProblems()).isEmpty();
    }

    @Test
    void aSaveAndRestoreTheVmRefusesFailsTheTestAtItsLine() {
        assertRejected(
                "// module: a\nvar lair = new Villain(\"Morg\").lair();\nprint(1); // expect: 1\n"
                        + "// setup: save and restore\n// module: b\nprint(2); // expect: 2",
                "line 4: save and restore failed: cannot save: no codec for be.imgn.script.testsuite.fixtures.Lair");
    }

    /// The end state of every file is saved and restored (milestone 7 plan, refinement 10); a refusal is a
    /// problem unless `// setup: no round trip` names it.
    @Test
    void anEndStateThatCannotRoundTripIsAProblem() {
        var holding = "var lair = new Villain(\"Morg\").lair();\nprint(1); // expect: 1";
        var refusal = "cannot save: no codec for be.imgn.script.testsuite.fixtures.Lair";

        var failing = StandardTestHost.run(parse(holding));
        var optedOut = StandardTestHost.run(parse("// setup: no round trip: " + refusal + "\n" + holding));
        var otherRefusal = StandardTestHost.run(parse("// setup: no round trip: cannot restore\n" + holding));

        assertThat(failing.roundTripProblems())
                .containsExactly("the round trip of the end state failed: " + refusal + " at 'sample.lair'");
        assertThat(optedOut.roundTripProblems()).isEmpty();
        assertThat(otherRefusal.roundTripProblems()).isEqualTo(failing.roundTripProblems());
    }

    /// An opt-out that no longer holds is a problem, so that no file stays out of the round trip silently.
    @Test
    void aStaleNoRoundTripDirectiveIsAProblem() {
        var outcome = StandardTestHost.run(parse("// setup: no round trip: cannot save\nprint(1); // expect: 1"));

        assertThat(outcome.roundTripProblems())
                .containsExactly("the file opts out of the round trip (cannot save), but its end state round-trips: "
                        + "remove the directive");
        assertThat(OutcomeComparison.mismatches(parse("print(1); // expect: 1"), outcome))
                .containsExactly(outcome.roundTripProblems().getFirst());
    }

    /// The migration of the restores gives each mismatch the first answer that names it, else the default's.
    @Test
    void migrationAnswersResolveTheMismatchesTheyName() {
        var migration = new SuiteMigration();
        migration.add(new MigrationAnswer(1, MigrationAnswer.Action.DROP_VARIABLE, "m.x", null));
        migration.add(new MigrationAnswer(2, MigrationAnswer.Action.RENAME_TYPE, "m.T", "U"));
        migration.add(new MigrationAnswer(3, MigrationAnswer.Action.REBIND, "m.f", "n.g"));
        migration.add(new MigrationAnswer(4, MigrationAnswer.Action.REBIND, "m.h", "g"));
        migration.add(new MigrationAnswer(5, MigrationAnswer.Action.UNAVAILABLE, "m.make.<lambda>#1", null));

        assertThat(migration.resolve(new Mismatch.VariableMissing("m", "x", "i32")))
                .hasToString(Resolution.drop().toString());
        assertThat(migration.resolve(new Mismatch.VariableMissing("m", "y", "i32")))
                .hasToString(Resolution.fail().toString());
        assertThat(migration.resolve(new Mismatch.TypeMissing("m.T")))
                .hasToString(Resolution.rename("m.U").toString());
        assertThat(migration.resolve(new Mismatch.FunctionMissing("m.f", "fn()", "it is gone", "m.v")))
                .hasToString(Resolution.rebind("n", "g").toString());
        assertThat(migration.resolve(new Mismatch.FunctionMissing("m.h", "fn()", "it is gone", "m.v")))
                .hasToString(Resolution.rebind("m", "g").toString());
        assertThat(migration.resolve(new Mismatch.LambdaSubstituted("m.make.<lambda>#1", "m.make.<lambda>#2", true)))
                .hasToString(Resolution.unavailable().toString());
    }

    /// The migration also answers the mismatches only a restore of changed code meets, and resolves converters and
    /// values when the answer is read: each answer gives the resolution its action names.
    @Test
    void migrationAnswersOfEveryKindResolveTheirMismatches() {
        var migration = new SuiteMigration();
        migration.add(new MigrationAnswer(1, MigrationAnswer.Action.RENAME_MODULE, "inventory", "bag"));
        migration.add(new MigrationAnswer(2, MigrationAnswer.Action.CONVERT_HOST_VARIABLE, "gold", "float"));
        migration.add(new MigrationAnswer(3, MigrationAnswer.Action.REPLACE_FIELD, "m.T.f", "Direction.EAST"));
        migration.add(new MigrationAnswer(4, MigrationAnswer.Action.ACCEPT, "m.make.<lambda>#1", null));
        migration.add(new MigrationAnswer(5, MigrationAnswer.Action.CANCEL_EVENT, "tick", null));
        migration.add(new MigrationAnswer(6, MigrationAnswer.Action.REPLACE_CODEC, "Counter", "null"));
        migration.add(new MigrationAnswer(7, MigrationAnswer.Action.REPLACE_ENUM, "Direction.NORTH", "Lever.UP"));
        migration.add(new MigrationAnswer(8, MigrationAnswer.Action.REPLACE_VALUE, "m.price", "4"));
        migration.add(new MigrationAnswer(9, MigrationAnswer.Action.DROP_HOST_ARRAY, "scores", null));

        assertThat(answerOf(migration, new Mismatch.ModuleMissing("inventory")))
                .isEqualTo(new Answer(Answer.Kind.RENAME, "bag", null, null, null));
        var converted = answerOf(migration, new Mismatch.HostVariableTypeChanged("gold", "i32", "f32"));
        assertThat(converted.kind()).isEqualTo(Answer.Kind.CONVERT);
        assertThat(requireNonNull(converted.converter()).apply(3)).isEqualTo(3.0f);
        assertThat(answerOf(migration, new Mismatch.FieldAdded("m.T", "f", "Direction")))
                .isEqualTo(new Answer(Answer.Kind.REPLACE, null, null, Direction.EAST, null));
        assertThat(answerOf(migration, new Mismatch.LambdaSubstituted("m.make.<lambda>#1", "m.make.<lambda>#1", false))
                        .kind())
                .isEqualTo(Answer.Kind.ACCEPT);
        assertThat(answerOf(migration, new Mismatch.EventMissing("tick", "it is not declared"))
                        .kind())
                .isEqualTo(Answer.Kind.CANCEL);
        assertThat(answerOf(migration, new Mismatch.CodecMissing("Counter", "m.c")))
                .isEqualTo(new Answer(Answer.Kind.REPLACE, null, null, null, null));
        assertThat(answerOf(migration, new Mismatch.EnumConstantMissing("Direction", "NORTH", "m.d")))
                .isEqualTo(new Answer(Answer.Kind.REPLACE, null, null, Lever.UP, null));
        assertThat(answerOf(migration, new Mismatch.ValueRejected("m.price", "no", null)))
                .isEqualTo(new Answer(Answer.Kind.REPLACE, null, null, 4, null));
        assertThat(answerOf(migration, new Mismatch.HostArrayMismatch("scores", "gone"))
                        .kind())
                .isEqualTo(Answer.Kind.DROP);
        assertThat(answerOf(migration, new Mismatch.HostArrayMismatch("flags", "gone"))
                        .kind())
                .isEqualTo(Answer.Kind.FAIL);
    }

    /// A `// reload:` batch reloads its modules in the running VM, prints its report as `migration:` lines and
    /// records its success; the file goes on with the new versions.
    @Test
    void aReloadBatchRunsTheNewVersionsAndPrintsItsReport() {
        var script = parse("""
                // module: a
                export var x = 1;
                export var gone = 2;
                export global fn show() -> i32 {
                    return x;
                }
                // setup: migration drop variable a.gone
                // reload: a
                export var x = 5;
                export global fn show() -> i32 {
                    return x * 10;
                }
                // snippet: i32
                show() // expect: 10""");

        var outcome = StandardTestHost.run(script);

        assertThat(outcome.output())
                .containsExactly(
                        "migration: module 'a': variable 'gone' of type 'i32' is not in the current code", "10");
        assertThat(outcome.batches()).containsExactly(new Outcome.BatchResult(8, null));
        assertThat(outcome.classProblems()).isEmpty();
        assertThat(outcome.roundTripProblems()).isEmpty();
    }

    /// A reload that fails records its failure and prints its unresolved mismatches; the file goes on in the VM as
    /// it was, which saves the same bytes as before.
    @Test
    void aFailedReloadLeavesTheVmAsItWas() {
        var script = parse("""
                // module: a
                export var x = 1;
                export global fn show() -> i32 {
                    return x;
                }
                // reload: a
                // expect reload error: the save does not match the current code (1 unresolved):
                // expect: migration: module 'a': variable 'x' was of type 'i32' and is now of type 'string'
                export var x = "one";
                export global fn show() -> i32 {
                    return 2;
                }
                // snippet: i32
                show() // expect: 1""");

        var outcome = StandardTestHost.run(script);

        assertThat(outcome.output())
                .containsExactly(
                        "migration: module 'a': variable 'x' was of type 'i32' and is now of type 'string'", "1");
        assertThat(outcome.batches()).hasSize(1);
        assertThat(outcome.batches().getFirst().failure())
                .startsWith("the save does not match the current code (1 unresolved):");
        assertThat(outcome.classProblems()).isEmpty();
        assertThat(OutcomeComparison.mismatches(script, outcome)).isEmpty();
    }

    /// A `// restore:` batch saves the VM and restores the save into a new VM of the restore engine, with the
    /// modules' texts as the batch changes them; a removed module is left out, and the file goes on in the new VM.
    @Test
    void aRestoreBatchGoesOnInANewVmOfTheRestoreEngine() {
        var script = parse("""
                // setup: restore engine without codec Counter
                // module: keep
                export var count = 3;
                export global fn show() -> i32 {
                    return count;
                }
                // module: gone
                export var held: Counter? = new Counter(1);
                // setup: migration drop module gone
                // restore: gone removed
                // restore: keep
                export var count = 0;
                export global fn show() -> i32 {
                    return count + 100;
                }
                // snippet: i32
                show() // expect: 103""");

        var outcome = StandardTestHost.run(script);

        assertThat(outcome.output()).containsExactly("migration: module 'gone' is not in the current code", "103");
        assertThat(outcome.batches()).containsExactly(new Outcome.BatchResult(10, null));
        assertThat(outcome.classProblems()).isEmpty();
        assertThat(outcome.roundTripProblems()).isEmpty();
    }

    /// A restore that fails records its failure; the file goes on in the VM it saved.
    @Test
    void aFailedRestoreStaysInTheSavedVm() {
        var script = parse("""
                // setup: restore engine without codec Counter
                // module: keep
                export var held: Counter? = new Counter(4);
                export global fn show() -> i32 {
                    return 4;
                }
                // restore: keep
                export var held: Counter? = new Counter(4);
                export global fn show() -> i32 {
                    return -1;
                }
                // snippet: i32
                show() // expect: 4""");

        var outcome = StandardTestHost.run(script);

        assertThat(outcome.output())
                .containsExactly("migration: no codec named 'Counter' for the value at 'keep.held'", "4");
        assertThat(outcome.batches().getFirst().failure())
                .isEqualTo("the save does not match the current code (1 unresolved):");
        assertThat(outcome.classProblems()).isEmpty();
    }

    /// A batch section that does not compile reports its diagnostics, as a module section does, and runs nothing.
    @Test
    void aBatchThatDoesNotCompileReportsItsDiagnostics() {
        var script = parse("""
                // module: a
                export var x = 1;
                // reload: a
                export var x = y; // expect error E0201: unknown name 'y'""");

        var outcome = StandardTestHost.run(script);

        assertThat(outcome.diagnostics()).extracting(Diagnostic::message).containsExactly("unknown name 'y'");
        assertThat(requireNonNull(outcome.diagnostics().getFirst().location()).line())
                .isEqualTo(4);
        assertThat(outcome.batches()).isEmpty();
    }

    private static Answer answerOf(SuiteMigration migration, Mismatch mismatch) {
        return ApiAccess.factory().answerOf(migration.resolve(mismatch));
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
