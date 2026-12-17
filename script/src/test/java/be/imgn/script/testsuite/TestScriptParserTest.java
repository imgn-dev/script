package be.imgn.script.testsuite;

import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import be.imgn.script.Diagnostic;
import be.imgn.script.ResourceLimits;
import be.imgn.script.ScriptType;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.ExpectedResult;
import be.imgn.script.testsuite.Expectation.ExpectedDiagnostic;
import be.imgn.script.testsuite.Expectation.ExpectedInstallTrap;
import be.imgn.script.testsuite.Expectation.ExpectedOutput;
import be.imgn.script.testsuite.Expectation.ExpectedTrap;
import be.imgn.script.testsuite.Expectation.ExpectedTrapOwner;
import be.imgn.script.testsuite.fixtures.BadInputException;
import be.imgn.script.testsuite.fixtures.Counter;
import be.imgn.script.testsuite.fixtures.Hero;
import be.imgn.script.testsuite.fixtures.Named;
import be.imgn.script.testsuite.fixtures.NotFoundException;
import be.imgn.script.testsuite.fixtures.Particle;
import be.imgn.script.testsuite.fixtures.Placement;
import be.imgn.script.testsuite.fixtures.Position;
import be.imgn.script.testsuite.fixtures.Probe;
import be.imgn.script.testsuite.fixtures.Quests;
import be.imgn.script.testsuite.fixtures.RuleException;
import be.imgn.script.testsuite.fixtures.Stats;
import be.imgn.script.testsuite.fixtures.Strict;
import be.imgn.script.testsuite.fixtures.Triangle;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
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
    void readsATrapOwner() {
        var script = parse("print(1 / 0); // expect trap: integer division by zero\n// expect trap owner: greedy");

        assertThat(script.expectedTrapOwner()).contains(new ExpectedTrapOwner(2, "greedy"));
    }

    @Test
    void readsATrapFunctionAndEntry() {
        var script = parse("""
                print(1 / 0); // expect trap: integer division by zero
                // expect trap function: lambda game update.<lambda>
                // expect trap entry: handler game on entity.hit""");

        assertThat(script.expectedTrapFunctions())
                .containsExactly(
                        new Expectation.ExpectedTrapFunction(2, false, "lambda game update.<lambda>"),
                        new Expectation.ExpectedTrapFunction(3, true, "handler game on entity.hit"));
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
    void readsMeteringAndLimitsSetupDirectives() {
        var limited = parse("""
                // setup: limits executionBudget=500 callDepth=64
                // setup: limits none
                // setup: limits allocationBudget=0
                print(1); // expect: 1""");
        var metered = parse("""
                // setup: metered
                print(1); // expect: 1""");

        assertThat(limited.metered()).isTrue();
        assertThat(limited.sections().getFirst().setup())
                .containsExactly(
                        new SetupStep.Limits(
                                1, ResourceLimits.NONE.withExecutionBudget(500).withCallDepth(64)),
                        new SetupStep.Limits(2, ResourceLimits.NONE),
                        new SetupStep.Limits(3, ResourceLimits.NONE.withAllocationBudget(0)));
        assertThat(metered.metered()).isTrue();
        assertThat(parse("print(1); // expect: 1").metered()).isFalse();
    }

    @Test
    void readsTheTransactionalSetupDirective() {
        var transactional = parse("""
                // setup: transactional
                print(1); // expect: 1""");

        assertThat(transactional.transactional()).isTrue();
        assertThat(transactional.sections().getFirst().setup()).isEmpty();
        assertThat(parse("print(1); // expect: 1").transactional()).isFalse();
        assertFails("print(1); // expect: 1\n// setup: transactional", "setup transactional");
        assertFails(
                "// setup: transactional\n// setup: transactional\nprint(1); // expect: 1",
                "line 2: a second setup transactional directive");
    }

    @Test
    void malformedLimitsSetupDirectivesFail() {
        assertFails("// setup: limits steps=5\nprint(1); // expect: 1", "line 1: no limit is named steps");
        assertFails(
                "// setup: limits executionBudget=0\nprint(1); // expect: 1",
                "line 1: a limit must be positive and fit its component: 0");
        assertFails(
                "// setup: limits callDepth=-3\nprint(1); // expect: 1",
                "line 1: a limit is NAME=VALUE, VALUE positive: callDepth=-3");
        assertFails(
                "// setup: limits callDepth=4294967296\nprint(1); // expect: 1",
                "line 1: callDepth must fit an int: 4294967296");
        assertFails("print(1); // expect: 1\n// setup: metered", "setup metered");
    }

    @Test
    void readsEventTrapsSetupDirectives() {
        var script = parse("""
                // setup: event traps continue
                // setup: event traps stop
                print(1); // expect: 1""");

        assertThat(script.sections().getFirst().setup())
                .containsExactly(new SetupStep.EventTraps(1, false), new SetupStep.EventTraps(2, true));
    }

    /// `// setup: disable` and `// setup: enable` (milestone 8 design 16.1).
    @Test
    void readsDisableAndEnableSetupDirectives() {
        var script = parse("""
                // setup: disable lib
                // setup: enable lib
                print(1); // expect: 1""");

        assertThat(script.sections().getFirst().setup())
                .containsExactly(
                        new SetupStep.SwitchModule(1, "lib", false), new SetupStep.SwitchModule(2, "lib", true));
    }

    /// `// setup: watch` names a global path, or a module's variable with `in` (milestone 9 design 3).
    @Test
    void readsWatchSetupDirectives() {
        var script = parse("""
                // setup: watch player.hp
                // setup: watch hero.stats.hp in combat
                print(1); // expect: 1""");

        assertThat(script.sections().getFirst().setup())
                .containsExactly(
                        new SetupStep.Watch(1, "player.hp", null), new SetupStep.Watch(2, "hero.stats.hp", "combat"));
        assertFails("// setup: watch\nprint(1); // expect: 1", "malformed setup directive");
    }

    /// `// inspect: NAME` belongs to the module or snippet section it stands in (milestone 9 design 2).
    @Test
    void readsInspectDirectivesOfTheirSection() {
        var script = parse("""
                var x = 1;
                // inspect: x
                // snippet: void
                print(1); // expect: 1
                // inspect: m.x
                // inspect: gold""");

        assertThat(((TestScript.ModuleSection) script.sections().getFirst()).inspections())
                .containsExactly(new TestScript.Inspect(2, "x"));
        assertThat(((TestScript.SnippetSection) script.sections().get(1)).inspections())
                .containsExactly(new TestScript.Inspect(5, "m.x"), new TestScript.Inspect(6, "gold"));
        assertFails("// inspect: x y\nvar x = 1;", "malformed inspect directive");
        assertFails("var x = 1; // inspect: x", "malformed inspect directive");
        assertFails(
                "// inspect: x\n// module: m\nvar x = 1;", "an inspect directive must be inside a module or snippet");
    }

    /// `// expect faults:` names each module once, with its count.
    @Test
    void readsExpectedFaults() {
        var script = parse("print(1); // expect: 1\n// expect faults: a=2 b=0");

        assertThat(script.expectedFaults().orElseThrow().counts())
                .containsExactly(Map.entry("a", 2L), Map.entry("b", 0L));
        assertFails("print(1); // expect: 1\n// expect faults: a=1 a=2", "a fault count is NAME=N");
        assertFails("print(1); // expect: 1\n// expect faults: a=x", "a fault count is NAME=N");
        assertFails("print(1); // expect: 1\n// expect faults: a=1\n// expect faults: b=1", "at most once");
        assertFails("// setup: disable\nprint(1); // expect: 1", "malformed setup directive");
    }

    @Test
    void malformedEventTrapsSetupDirectivesFail() {
        assertFails("// setup: event traps\nprint(1); // expect: 1", "malformed setup directive");
        assertFails("// setup: event traps pause\nprint(1); // expect: 1", "malformed setup directive");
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
    void readsPermitReplacementDirectivesBetweenSections() {
        var script = parse("""
                // module: waves
                export global fn spawnWave() { }
                // setup: permit replacement spawnWave by mod2
                // module: mod2
                export global fn spawnWave() { }
                print(1); // expect: 1""");

        assertThat(script.sections().get(1).setup())
                .containsExactly(new SetupStep.PermitReplacement(3, "spawnWave", "mod2"));
    }

    @Test
    void malformedPermitReplacementDirectivesFail() {
        assertFails("// setup: permit replacement roll\nprint(1); // expect: 1", "malformed setup directive");
        assertFails("// setup: permit replacement roll by\nprint(1); // expect: 1", "malformed setup directive");
        assertFails("// setup: permit roll by dice\nprint(1); // expect: 1", "malformed setup directive");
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
    void readsObjectSetupDirectives() throws NoSuchMethodException {
        var script = parse("""
                // setup: object hero = Hero("Aria, \\"the brave\\"")
                // setup: readonly object world.counter = Counter(-3)
                // setup: object probe = Probe()
                print(1); // expect: 1""");

        assertThat(script.sections().getFirst().setup())
                .containsExactly(
                        new SetupStep.DefineObject(
                                1,
                                "hero",
                                Hero.class.getConstructor(String.class),
                                List.of("Aria, \"the brave\""),
                                false),
                        new SetupStep.DefineObject(
                                2, "world.counter", Counter.class.getConstructor(int.class), List.of(-3), true),
                        new SetupStep.DefineObject(3, "probe", Probe.class.getConstructor(), List.of(), false));
    }

    @Test
    void objectSetupDirectivesNeedAConstructorTakingTheirLiterals() {
        assertFails(
                "// setup: object c = Counter(1.5, true, \"a\")\nprint(1); // expect: 1",
                "line 1: the fixture class Counter has no public constructor taking (f32, bool, string)");
        assertFails(
                "// setup: object c = Counter()\nprint(1); // expect: 1",
                "the fixture class Counter has no public constructor taking ()");
        assertFails("// setup: object d = Dragon()\nprint(1); // expect: 1", "line 1: unknown fixture class 'Dragon'");
    }

    @Test
    void malformedObjectSetupDirectivesFail() {
        assertFails("// setup: object h = Hero\nprint(1); // expect: 1", "malformed setup directive");
        assertFails("// setup: object h: Hero = Hero(\"a\")\nprint(1); // expect: 1", "malformed setup directive");
        assertFails("// setup: object h = Hero(Aria)\nprint(1); // expect: 1", "is not a list of literal arguments");
        assertFails("// setup: object h = Hero(\"a\",)\nprint(1); // expect: 1", "is not a list of literal arguments");
        assertFails("// setup: object c = Counter(1 + 1)\nprint(1); // expect: 1", "is not a list of literal");
        assertFails("// setup: object c = Counter(2147483648)\nprint(1); // expect: 1", "is not a list of literal");
        assertFails("// setup: object h = Hero(-\"a\")\nprint(1); // expect: 1", "is not a list of literal");
        assertFails("// setup: object h = Hero(\"a)\nprint(1); // expect: 1", "is not a list of literal");
    }

    @Test
    void readsNullableTypesAndNullInVariableSetupDirectives() {
        var script = parse("""
                // setup: variable target: Hero? = null
                // setup: readonly nobody: Named? = null
                // setup: variable title: string? = null
                // setup: variable name: string? = "Aria"
                print(1); // expect: 1""");

        assertThat(script.sections().getFirst().setup())
                .containsExactly(
                        new SetupStep.DefineVariable(
                                1, "target", ScriptType.of(Hero.class).nullable(), null, false),
                        new SetupStep.DefineVariable(
                                2, "nobody", ScriptType.of(Named.class).nullable(), null, true),
                        new SetupStep.DefineVariable(3, "title", ScriptType.STRING.nullable(), null, false),
                        new SetupStep.DefineVariable(4, "name", ScriptType.STRING.nullable(), "Aria", false));
    }

    @Test
    void variableSetupDirectivesOfClassesAndNullableTypesFailLoudly() {
        assertFails("// setup: variable h: Hero = null\nprint(1); // expect: 1", "'null' needs a nullable type");
        assertFails("// setup: variable n: i32 = null\nprint(1); // expect: 1", "'null' needs a nullable type");
        assertFails("// setup: variable h: Hero? = \"a\"\nprint(1); // expect: 1", "'// setup: object' defines one");
        assertFails("// setup: variable n: i32? = null\nprint(1); // expect: 1", "only 'string' and classes");
        assertFails("// setup: variable d: Dragon? = null\nprint(1); // expect: 1", "unknown type 'Dragon?'");
        assertFails("// setup: variable d: BaseObject? = null\nprint(1); // expect: 1", "unknown type 'BaseObject?'");
        assertFails("// setup: constant h: Hero? = null\nprint(1); // expect: 1", "a constant is of type i32");
        assertFails("// setup: constant s: string? = \"a\"\nprint(1); // expect: 1", "a constant is of type i32");
        assertFails("// setup: variable s: string? = 1\nprint(1); // expect: 1", "not a literal of type 'string'");
    }

    /// A variable of a fixture record's type takes a parenthesised list of its components: numbers, with a `-`,
    /// strings, `null` for a nullable component, an object of a fixture class, a nested record as a list.
    @Test
    void readsRecordValuesInVariableSetupDirectives() {
        var script = parse("""
                // setup: variable world.spawn: Position = (1.0, -2.5, 3.0)
                // setup: readonly stats: Stats = (-10, 5)
                // setup: variable placement: Placement = ("gate", (1.0, 2.0, 3.0), Hero("Aria"), null)
                // setup: variable aimed: Placement = ("tower", (0.0, 0.0, 0.0), null, (4.0, 5.0, 6.0))
                print(1); // expect: 1""");

        var setup = script.sections().getFirst().setup();
        assertThat(setup.subList(0, 2))
                .containsExactly(
                        new SetupStep.DefineVariable(
                                1, "world.spawn", ScriptType.of(Position.class), new Position(1, -2.5f, 3), false),
                        new SetupStep.DefineVariable(2, "stats", ScriptType.of(Stats.class), new Stats(-10, 5), true));
        var placement = (Placement) requireNonNull(((SetupStep.DefineVariable) setup.get(2)).value());
        assertThat(placement.label()).isEqualTo("gate");
        assertThat(placement.at()).isEqualTo(new Position(1, 2, 3));
        assertThat(requireNonNull(placement.owner()).name()).isEqualTo("Aria");
        assertThat(placement.target()).isNull();
        var aimed = (SetupStep.DefineVariable) setup.get(3);
        assertThat(aimed.type()).isEqualTo(ScriptType.of(Placement.class));
        assertThat(aimed.value()).isEqualTo(new Placement("tower", new Position(0, 0, 0), null, new Position(4, 5, 6)));
    }

    /// A host array directive lists literal elements of `i32`, `f32` or `bool`, or values of a fixture record, which
    /// may hold commas inside their parentheses; `[]` is empty. The file's engine declares each one.
    @Test
    void readsHostArraySetupDirectives() {
        var script = parse("""
                // setup: hostarray scores: i32 = [1, -2, 3]
                // setup: hostarray flags: bool = []
                // setup: hostarray world.particles: Particle = [((1.0, 2.0, 3.0), (0.0, 0.0, -1.0), true), \
                ((0.0, 0.0, 0.0), (1.0, 1.0, 1.0), false)]
                print(1); // expect: 1""");

        assertThat(script.sections().getFirst().setup())
                .containsExactly(
                        new SetupStep.DefineHostArray(1, "scores", ScriptType.I32, List.of(1, -2, 3)),
                        new SetupStep.DefineHostArray(2, "flags", ScriptType.BOOL, List.of()),
                        new SetupStep.DefineHostArray(
                                3,
                                "world.particles",
                                ScriptType.of(Particle.class),
                                List.of(
                                        new Particle(new Position(1, 2, 3), new Position(0, 0, -1), true),
                                        new Particle(new Position(0, 0, 0), new Position(1, 1, 1), false))));
        assertThat(script.hostArrays()).hasSize(3);
    }

    @Test
    void hostArraySetupDirectivesFailLoudly() {
        assertFails("// setup: hostarray s: string = [\"a\"]\nprint(1); // expect: 1", "not 'string'");
        assertFails("// setup: hostarray h: Hero = []\nprint(1); // expect: 1", "not 'Hero'");
        assertFails("// setup: hostarray s: i32 = [1.0]\nprint(1); // expect: 1", "not a literal of type 'i32'");
        assertFails("// setup: hostarray s: i32 = [1, ]\nprint(1); // expect: 1", "not a literal of type 'i32'");
        assertFails(
                "// setup: hostarray p: Position = [(1.0, 2.0)]\nprint(1); // expect: 1", "not a value of the record");
        assertFails("// setup: hostarray s: i32 = [1))\nprint(1); // expect: 1", "malformed setup directive");
        assertFails("// setup: hostarray s: i32 = [(1))]\nprint(1); // expect: 1", "unbalanced parentheses");
    }

    @Test
    void recordSetupDirectivesFailLoudly() {
        assertFails("// setup: variable p: Position? = null\nprint(1); // expect: 1", "never nullable");
        assertFails("// setup: constant p: Position = (1.0, 2.0, 3.0)\nprint(1); // expect: 1", "never nullable");
        assertFails("// setup: variable p: Position = (1.0, 2.0)\nprint(1); // expect: 1", "not a value of the record");
        assertFails("// setup: variable p: Position = (1, 2, 3)\nprint(1); // expect: 1", "not a value of the record");
        assertFails("// setup: variable p: Position = null\nprint(1); // expect: 1", "not a value of the record");
        assertFails(
                "// setup: variable p: Placement = (\"a\", null, null, null)\nprint(1); // expect: 1",
                "not a value of the record Placement");
        assertFails(
                "// setup: variable p: Placement = (\"a\", (1.0, 2.0, 3.0), Counter(1), null)\nprint(1); // expect: 1",
                "'Counter' is not a fixture class of type Hero");
        assertFails("// setup: variable s: Strict = (-1)\nprint(1); // expect: 1", "the constructor of Strict failed");
    }

    @Test
    void readsClassSetupDirectivesApartFromTheSections() {
        var script = parse("""
                // setup: class Hero as Champion expose name, tag hide kind nullmarked allowerased
                // setup: class Counter hide add
                // setup: variable best: Champion? = null
                print(1); // expect: 1""");

        assertThat(script.classDirectives())
                .containsExactly(
                        new ClassDirective(
                                1,
                                Hero.class,
                                "Champion",
                                List.of("name", "tag"),
                                List.of("kind"),
                                List.of(),
                                List.of(),
                                true,
                                true,
                                List.of()),
                        new ClassDirective(
                                2,
                                Counter.class,
                                null,
                                List.of(),
                                List.of("add"),
                                List.of(),
                                List.of(),
                                false,
                                false,
                                List.of()));
        assertThat(script.sections().getFirst().setup())
                .containsExactly(new SetupStep.DefineVariable(
                        3, "best", ScriptType.of(Hero.class).nullable(), null, false));
    }

    @Test
    void classSetupDirectivesOverrideTheNullnessOfMembers() {
        var script = parse("""
                // setup: class Nullness nullable leader, name nonnull companion
                print(1); // expect: 1""");

        var directive = script.classDirectives().getFirst();
        assertThat(directive.nullable()).containsExactly("leader", "name");
        assertThat(directive.nonNull()).containsExactly("companion");
    }

    @Test
    void aRenamedClassGoesByItsNewNameInLaterDirectives() {
        assertFails(
                "// setup: class Hero as Champion\n// setup: variable h: Hero? = null\nprint(1); // expect: 1",
                "line 2: unknown type 'Hero?'");
        assertFails(
                "// setup: class Hero as Champion\n// setup: object h = Hero(\"a\")\nprint(1); // expect: 1",
                "line 2: unknown fixture class 'Hero'");
    }

    /// A fixture declared only on request needs no option: the directive is what declares it.
    @Test
    void aClassDirectiveOfAFixtureDeclaredOnRequestNeedsNoOption() {
        var script = parse("// setup: class Triangle\nprint(1); // expect: 1");

        assertThat(script.classDirectives())
                .containsExactly(new ClassDirective(
                        1, Triangle.class, null, List.of(), List.of(), List.of(), List.of(), false, false, List.of()));
    }

    @Test
    void malformedClassSetupDirectivesFail() {
        assertFails("// setup: class\nprint(1); // expect: 1", "malformed setup class directive (no fixture class)");
        assertFails("// setup: class Dragon hide x\nprint(1); // expect: 1", "line 1: unknown fixture class 'Dragon'");
        assertFails("// setup: class Hero\nprint(1); // expect: 1", "needs at least one option");
        assertFails("// setup: class Hero as\nprint(1); // expect: 1", "(it ends too early)");
        assertFails("// setup: class Hero hide a,\nprint(1); // expect: 1", "(it ends too early)");
        assertFails("// setup: class Hero hide a,b\nprint(1); // expect: 1", "('a,b' is not a name)");
        assertFails("// setup: class Hero hide  a\nprint(1); // expect: 1", "('' is not a name)");
        assertFails("// setup: class Hero as 1x\nprint(1); // expect: 1", "('1x' is not a name)");
        assertFails(
                "// setup: class Hero nullmarked nullmarked\nprint(1); // expect: 1", "('nullmarked' appears twice)");
        assertFails("// setup: class Hero hide a hide b\nprint(1); // expect: 1", "('hide' appears twice)");
        assertFails("// setup: class Hero nullable\nprint(1); // expect: 1", "(it ends too early)");
        assertFails("// setup: class Hero nonnull a,\nprint(1); // expect: 1", "(it ends too early)");
        assertFails("// setup: class Hero nonnull 1x\nprint(1); // expect: 1", "('1x' is not a name)");
        assertFails("// setup: class Hero nullable a nullable b\nprint(1); // expect: 1", "('nullable' appears twice)");
        assertFails("// setup: class Hero nonnull a nonnull b\nprint(1); // expect: 1", "('nonnull' appears twice)");
        assertFails("// setup: class Hero rename x\nprint(1); // expect: 1", "(unknown option 'rename')");
        assertFails("// setup: class Hero map name Failure\nprint(1); // expect: 1", "a mapping is 'member:");
        assertFails(
                "// setup: class Quests map find: NotFoundException,\nprint(1); // expect: 1", "(it ends too early)");
    }

    @Test
    void classSetupDirectivesMapExceptionsByNameAndByMember() throws NoSuchMethodException {
        var script = parse("""
                // setup: class Quests map find: NotFoundException, new: RuleException, pick(String): BadInputException
                print(1); // expect: 1""");

        assertThat(script.classDirectives().getFirst().mappings())
                .containsExactly(
                        new ClassDirective.Mapping("find", null, NotFoundException.class),
                        new ClassDirective.Mapping("new", null, RuleException.class),
                        new ClassDirective.Mapping(
                                "pick", Quests.class.getMethod("pick", String.class), BadInputException.class));
    }

    @Test
    void classSetupDirectivesMapOnlyExceptionFixturesOfExistingMembers() {
        assertFails(
                "// setup: class Quests map find: IllegalStateException\nprint(1); // expect: 1",
                "(unknown exception fixture 'IllegalStateException')");
        assertFails(
                "// setup: class Quests map pick(long): BadInputException\nprint(1); // expect: 1",
                "(no public member pick[long] in Quests)");
        assertFails(
                "// setup: class Quests map pick(int: BadInputException\nprint(1); // expect: 1",
                "(a member is 'name(Type,Type)')");
    }

    @Test
    void classSetupDirectivesComeFirstAndOncePerClass() {
        var rule = "must come before every section, every other setup directive and all code";
        assertFails(
                "// setup: seed 1\n// setup: class Hero hide tag\nprint(1); // expect: 1",
                "line 2: a setup class directive " + rule);
        assertFails("print(1); // expect: 1\n// setup: class Hero hide tag", rule);
        assertFails("// module: first\n// setup: class Hero hide tag\nprint(1); // expect: 1", rule);
        assertFails("print(1); // setup: class Hero hide tag\n// expect: 1", "alone on its line");
        assertFails(
                "// setup: class Hero hide tag\n// setup: class Hero hide name\nprint(1); // expect: 1",
                "line 2: a second setup class directive for the fixture class Hero");
    }

    @Test
    void readsStructSetupDirectivesApartFromTheSections() {
        var script = parse("""
                // setup: class Hero hide tag
                // setup: struct Stats as Points
                // setup: struct Strict
                // setup: record Position as vec3
                print(1); // expect: 1""");

        assertThat(script.structDirectives())
                .containsExactly(
                        new StructDirective(2, Stats.class, false, "Points"),
                        new StructDirective(3, Strict.class, false, null),
                        new StructDirective(4, Position.class, true, "vec3"));
        assertThat(script.classDirectives()).hasSize(1);
        assertThat(script.sections().getFirst().setup()).isEmpty();
    }

    @Test
    void malformedStructSetupDirectivesFail() {
        assertFails("// setup: struct Dragon\nprint(1); // expect: 1", "line 1: unknown fixture record 'Dragon'");
        assertFails("// setup: struct Hero\nprint(1); // expect: 1", "line 1: unknown fixture record 'Hero'");
        assertFails("// setup: record Position\nprint(1); // expect: 1", "line 1: malformed setup struct directive");
        assertFails("// setup: struct Stats as\nprint(1); // expect: 1", "line 1: malformed setup struct directive");
    }

    @Test
    void structSetupDirectivesComeFirstAndOncePerRecord() {
        var rule = "must come before every section, every other setup directive and all code";
        assertFails(
                "// setup: seed 1\n// setup: struct Stats as Points\nprint(1); // expect: 1",
                "line 2: a setup struct directive " + rule);
        assertFails("// module: first\n// setup: record Position as vec3\nprint(1); // expect: 1", rule);
        assertFails(
                "// setup: struct Stats\n// setup: record Stats as vec2\nprint(1); // expect: 1",
                "line 2: a second setup struct directive for the fixture record Stats");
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
        assertFails("print(1); // expect: 1\n// expect trap owner: greedy", "a trap owner needs an expected trap");
        assertFails(
                "print(1 / 0); // expect trap: a\n// expect trap owner: b\n// expect trap owner: c",
                "at most one trap owner");
        assertFails("print(1 / 0); // expect trap: a\n// expect trap owner:", "malformed directive");
        assertFails(
                "print(1); // expect: 1\n// expect trap entry: function a b", "a trap function needs an expected trap");
        assertFails(
                "print(1 / 0); // expect trap: a\n// expect trap function: function a b\n"
                        + "// expect trap function: function a c",
                "at most one trap function");
        assertFails("print(1 / 0); // expect trap: a\n// expect trap entry: function", "malformed directive");
    }

    /// `expect install trap` belongs to the module section it is in (milestone 6 plan, refinement 3): each section
    /// expects at most one, and the file may go on after it.
    @Test
    void readsAnInstallTrapInEachModuleSection() {
        var script = parse("""
                // module: first
                print(1 / 0); // expect install trap: integer division by zero
                // module: second
                print(1); // expect: 1
                // module: third
                print(1 / 0); // expect install trap: integer division by zero
                """);

        assertThat(script.sections())
                .map(section -> ((TestScript.ModuleSection) section).installTrap())
                .containsExactly(
                        new ExpectedInstallTrap(2, "integer division by zero"),
                        null,
                        new ExpectedInstallTrap(6, "integer division by zero"));
        assertThat(script.expectedInstallTraps()).hasSize(2);
        assertThat(script.expectedTrap()).isEmpty();
    }

    @Test
    void installTrapRulesAreEnforced() {
        assertFails(
                "print(1 / 0); // expect install trap: a\nprint(1 / 0); // expect install trap: b",
                "line 2: a section can expect at most one install trap");
        assertFails(
                "// module: m\nprint(1); // expect: 1\n// snippet: i32\n1 / 0 // expect install trap: a",
                "line 3: a snippet section cannot expect an install trap");
        assertFails(
                "// expect install trap: a\n// module: m\nprint(1); // expect: 1",
                "line 1: an install trap must be expected inside a module section");
        assertFails(
                "// module: m\nprint(1 / 0); // expect install trap: a\n// module: n\nx; // expect error E0201: unknown"
                        + " name 'x'",
                "a test that expects compile errors cannot expect an install trap");
        assertFails(
                "// module: m\nprint(1 / 0); // expect trap: a\n// module: n\nprint(1 / 0); // expect install trap: b",
                "line 2: the expected trap must come after every expected install trap, the last on line 4");
    }

    /// `// setup: load together` makes the file's module sections one batch (milestone 6 design 13).
    @Test
    void readsTheLoadTogetherDirective() {
        var together = parse("// setup: load together\n// module: a\nprint(1); // expect: 1\n// module: b\nprint(2);");
        var apart = parse("// module: a\nprint(1); // expect: 1\n// module: b\nprint(2);");

        assertThat(together.loadTogether()).isTrue();
        assertThat(together.sections()).hasSize(2);
        assertThat(apart.loadTogether()).isFalse();
    }

    @Test
    void loadTogetherRulesAreEnforced() {
        assertFails(
                "// module: a\nprint(1); // expect: 1\n// setup: load together\n// module: b\nprint(2);",
                "line 3: a setup load together directive must come before every section");
        assertFails(
                "// setup: load together\n// setup: load together\n// module: a\nprint(1); // expect: 1\n"
                        + "// module: b\nprint(2);",
                "line 2: a second setup load together directive");
        assertFails(
                "// setup: load together\n// module: a\nprint(1); // expect: 1",
                "a file that loads its modules together needs at least two module sections");
        assertFails("// setup: load togther\nprint(1); // expect: 1", "line 1:");
    }

    /// `// setup: save and restore` is a setup step of the section after it (milestone 7 design 16.6).
    @Test
    void readsSaveAndRestoreDirectives() {
        var script = parse("""
                // setup: save and restore
                // module: a
                print(1); // expect: 1
                // setup: save and restore
                // module: b
                print(2); // expect: 2""");

        assertThat(script.sections().getFirst().setup()).containsExactly(new SetupStep.SaveAndRestore(1));
        assertThat(script.sections().get(1).setup()).containsExactly(new SetupStep.SaveAndRestore(4));
    }

    /// `// setup: save modules A, B and restore` saves the state of the modules named only.
    @Test
    void readsTheModulesASaveAndRestoreSaves() {
        var script = parse("""
                // module: a
                print(1); // expect: 1
                // setup: save modules a, b.c and restore
                // module: d
                print(2); // expect: 2""");

        assertThat(script.sections().get(1).setup())
                .containsExactly(new SetupStep.SaveAndRestore(3, List.of("a", "b.c")));
    }

    @Test
    void saveAndRestoreRulesAreEnforced() {
        assertFails("// setup: save and restore now\nprint(1); // expect: 1", "line 1: malformed setup directive");
        assertFails(
                "// setup: load together\n// module: a\nprint(1); // expect: 1\n// setup: save and restore\n"
                        + "// module: b\nprint(2);",
                "line 4: a file that loads its modules together cannot save and restore between them");
    }

    /// Each answer of `// setup: migration` (milestone 7 design 16.6), with its target and its argument: a new
    /// name, a converter or a value. The path of a value and the name of a function may hold spaces.
    @Test
    void readsMigrationAnswers() {
        var script = parse("""
                // setup: migration drop module m
                // setup: migration rename module m to n
                // setup: migration drop variable m.x
                // setup: migration rename variable m.x to y
                // setup: migration reset variable m.x
                // setup: migration convert variable m.x by float
                // setup: migration drop host variable gold
                // setup: migration rename host variable gold to coins
                // setup: migration reset host variable gold
                // setup: migration convert host variable gold by text
                // setup: migration drop type m.T
                // setup: migration rename type m.T to U
                // setup: migration drop field m.T.f
                // setup: migration rename field m.T.f to g
                // setup: migration replace field m.T.f with Direction.EAST
                // setup: migration reset field m.T.f
                // setup: migration convert field m.T.f by int
                // setup: migration rename variant m.T.V to W
                // setup: migration rebind m.f to g
                // setup: migration rename function m.f to g
                // setup: migration unavailable m.<module initialiser>.<lambda>
                // setup: migration cancel function m.on tick
                // setup: migration accept m.f.<lambda>#2
                // setup: migration cancel event game.tick
                // setup: migration rename event named to called
                // setup: migration replace codec Counter with null
                // setup: migration replace enum Direction.NORTH with Lever.UP
                // setup: migration drop value m.cells[Key { row: 1 }]
                // setup: migration replace value m.price with "four"
                // setup: migration drop host array scores
                print(1); // expect: 1""");

        assertThat(script.sections().getFirst().setup())
                .containsExactly(
                        migrate(1, MigrationAnswer.Action.DROP_MODULE, "m", null),
                        migrate(2, MigrationAnswer.Action.RENAME_MODULE, "m", "n"),
                        migrate(3, MigrationAnswer.Action.DROP_VARIABLE, "m.x", null),
                        migrate(4, MigrationAnswer.Action.RENAME_VARIABLE, "m.x", "y"),
                        migrate(5, MigrationAnswer.Action.RESET_VARIABLE, "m.x", null),
                        migrate(6, MigrationAnswer.Action.CONVERT_VARIABLE, "m.x", "float"),
                        migrate(7, MigrationAnswer.Action.DROP_HOST_VARIABLE, "gold", null),
                        migrate(8, MigrationAnswer.Action.RENAME_HOST_VARIABLE, "gold", "coins"),
                        migrate(9, MigrationAnswer.Action.RESET_HOST_VARIABLE, "gold", null),
                        migrate(10, MigrationAnswer.Action.CONVERT_HOST_VARIABLE, "gold", "text"),
                        migrate(11, MigrationAnswer.Action.DROP_TYPE, "m.T", null),
                        migrate(12, MigrationAnswer.Action.RENAME_TYPE, "m.T", "U"),
                        migrate(13, MigrationAnswer.Action.DROP_FIELD, "m.T.f", null),
                        migrate(14, MigrationAnswer.Action.RENAME_FIELD, "m.T.f", "g"),
                        migrate(15, MigrationAnswer.Action.REPLACE_FIELD, "m.T.f", "Direction.EAST"),
                        migrate(16, MigrationAnswer.Action.RESET_FIELD, "m.T.f", null),
                        migrate(17, MigrationAnswer.Action.CONVERT_FIELD, "m.T.f", "int"),
                        migrate(18, MigrationAnswer.Action.RENAME_VARIANT, "m.T.V", "W"),
                        migrate(19, MigrationAnswer.Action.REBIND, "m.f", "g"),
                        migrate(20, MigrationAnswer.Action.RENAME_FUNCTION, "m.f", "g"),
                        migrate(21, MigrationAnswer.Action.UNAVAILABLE, "m.<module initialiser>.<lambda>", null),
                        migrate(22, MigrationAnswer.Action.CANCEL_FUNCTION, "m.on tick", null),
                        migrate(23, MigrationAnswer.Action.ACCEPT, "m.f.<lambda>#2", null),
                        migrate(24, MigrationAnswer.Action.CANCEL_EVENT, "game.tick", null),
                        migrate(25, MigrationAnswer.Action.RENAME_EVENT, "named", "called"),
                        migrate(26, MigrationAnswer.Action.REPLACE_CODEC, "Counter", "null"),
                        migrate(27, MigrationAnswer.Action.REPLACE_ENUM, "Direction.NORTH", "Lever.UP"),
                        migrate(28, MigrationAnswer.Action.DROP_VALUE, "m.cells[Key { row: 1 }]", null),
                        migrate(29, MigrationAnswer.Action.REPLACE_VALUE, "m.price", "\"four\""),
                        migrate(30, MigrationAnswer.Action.DROP_HOST_ARRAY, "scores", null));
    }

    @Test
    void malformedMigrationAnswersFail() {
        var answers = "a migration answer is one of " + MigrationAnswerParser.forms() + ": ";
        assertThat(answers)
                .startsWith("a migration answer is one of drop module X, rename module X to Y, ")
                .contains("convert variable X by CONVERTER", "replace codec X with VALUE")
                .endsWith(", drop host array X, cancel coroutine X, reset coroutine X: ");
        assertFails("// setup: migration\nprint(1); // expect: 1", "line 1: malformed setup directive");
        assertFails("// setup: migration drop m.x\nprint(1); // expect: 1", "line 1: " + answers + "drop m.x");
        assertFails(
                "// setup: migration rename variable m.x\nprint(1); // expect: 1",
                "line 1: " + answers + "rename variable m.x");
        assertFails(
                "// setup: migration drop variable m.x to y\nprint(1); // expect: 1",
                "line 1: " + answers + "drop variable m.x to y");
        assertFails(
                "// setup: migration rebind m.f as g\nprint(1); // expect: 1",
                "line 1: " + answers + "rebind m.f as g");
        assertFails(
                "// setup: migration rename variable m.x to y z\nprint(1); // expect: 1",
                "line 1: " + answers + "rename variable m.x to y z");
        assertFails(
                "// setup: migration convert variable m.x by\nprint(1); // expect: 1",
                "line 1: " + answers + "convert variable m.x by");
    }

    @Test
    void migrationAnswersNameKnownConvertersAndValues() {
        assertFails(
                "// setup: migration convert variable m.x by halve\nprint(1); // expect: 1",
                "line 1: no converter named 'halve'; use one of ");
        assertFails(
                "// setup: migration replace field m.T.f with Direction.SIDEWAYS\nprint(1); // expect: 1",
                "line 1: the fixture enum Direction has no constant SIDEWAYS");
        assertFails(
                "// setup: migration replace field m.T.f with Counter.ONE\nprint(1); // expect: 1",
                "line 1: 'Counter' is no fixture enum");
    }

    /// `// reload: name` and `// restore: name` start the sections of batches (milestone 7 design 16.6): the
    /// consecutive sections of one route form a batch, the setup directives before it belong to its first
    /// section, and `// expect reload error:` or `// expect restore error:` inside it name its failure.
    @Test
    void readsReloadAndRestoreBatches() {
        var script = parse("""
                // module: a
                print(1); // expect: 1
                // setup: migration drop variable a.x
                // reload: a
                // expect reload error: the save does not match
                var y = 0;
                // reload: b
                var z = 0;
                // snippet: i32
                1 // expect: 1
                // restore: a
                var y = 0;
                // restore: b removed
                // restore talks about code, without a colon, so it is prose
                // snippet: i32
                2 // expect: 2""");

        var batches = script.batches();
        assertThat(batches).hasSize(2);
        var reload = batches.getFirst();
        assertThat(reload)
                .extracting(
                        TestScript.BatchSection::route,
                        TestScript.BatchSection::line,
                        TestScript.BatchSection::moduleName)
                .containsExactly(tuple(TestScript.Route.RELOAD, 4, "a"), tuple(TestScript.Route.RELOAD, 7, "b"));
        assertThat(reload.getFirst().setup())
                .containsExactly(migrate(3, MigrationAnswer.Action.DROP_VARIABLE, "a.x", null));
        assertThat(reload.getFirst().error())
                .isEqualTo(new Expectation.ExpectedBatchError(5, TestScript.Route.RELOAD, "the save does not match"));
        assertThat(reload.get(1).error()).isNull();
        assertThat(reload.getFirst().text().split("\n", -1)[5]).isEqualTo("var y = 0;");
        var restore = batches.get(1);
        assertThat(restore).extracting(TestScript.BatchSection::route).containsOnly(TestScript.Route.RESTORE);
        assertThat(restore).extracting(TestScript.BatchSection::removed).containsExactly(false, true);
        assertThat(restore.get(1).hasCode()).isFalse();
    }

    @Test
    void batchRulesAreEnforced() {
        var end = "\n// snippet: i32\n1 // expect: 1";
        assertFails("// reload: a b\nvar x = 0;" + end, "line 1: a batch directive is '// reload: name'");
        assertFails("// reload: a removed\nvar x = 0;" + end, "line 1: a reload cannot remove a module");
        assertFails(
                "// restore: a removed\nvar x = 0;" + end,
                "line 1: a restore section that removes its module holds no code");
        assertFails(
                "// reload: a\n// setup: migration drop variable a.x\n// reload: b\nvar x = 0;" + end,
                "line 2: a setup directive comes before the first section of a reload batch, not between its sections");
        assertFails(
                "// reload: a\nvar x = 0;\n// reload: a\nvar y = 0;" + end,
                "line 3: a second reload section of module 'a' in one batch");
        assertFails(
                "// reload: a\n// expect reload error: x\n// expect reload error: y\nvar x = 0;" + end,
                "line 3: a section can expect at most one reload error");
        assertFails(
                "// reload: a\n// expect reload error: x\n// reload: b\n// expect reload error: y\nvar x = 0;" + end,
                "line 3: a batch can expect at most one reload error");
        assertFails(
                "// reload: a\n// expect restore error: x\nvar x = 0;" + end,
                "line 2: a reload section cannot expect a restore error");
        assertFails(
                "// module: a\nprint(1); // expect: 1\n// expect reload error: x",
                "line 3: an expected reload error must be inside a reload section");
        assertFails(
                "// reload: a\nprint(1 / 0); // expect install trap: integer division by zero",
                "line 1: a reload section cannot expect an install trap: its modules are not installed");
        assertFails(
                "// setup: save and restore\n// restore: a\nvar x = 0;" + end,
                "line 1: a restore batch cannot save and restore before it: it restores itself");
        assertFails(
                "// setup: load together\n// module: a\nprint(1); // expect: 1\n// module: b\n// reload: a\nvar x = 0;",
                "a file that loads its modules together cannot reload or restore modules");
        assertFails("// reload: 1a\nvar x = 0;" + end, "line 1: '1a' is not a valid module name");
    }

    /// `// setup: restore engine EDIT` changes the engine of the file's restores of changed code.
    @Test
    void readsRestoreEngineDirectives() {
        var script = parse("""
                // setup: restore engine class Lever as Direction
                // setup: restore engine without event named
                // setup: restore engine event called: string, Counter
                // setup: restore engine without codec Counter
                // setup: restore engine without hostarray scores
                // setup: restore engine unsaved hostarray flags
                // setup: restore engine hostarray weights: i32 = [4, 5]
                // module: a
                print(1); // expect: 1
                // restore: a
                var x = 0;
                // snippet: i32
                1 // expect: 1""");

        var engine = script.restoreEngine();
        assertThat(engine.isSame()).isFalse();
        assertThat(engine.classes()).extracting(ClassDirective::line).containsExactly(1);
        assertThat(engine.withoutEvents()).containsExactly("named");
        assertThat(engine.events())
                .containsExactly(
                        new RestoreEngine.Event("called", List.of(ScriptType.STRING, ScriptType.of(Counter.class))));
        assertThat(engine.withoutCodecs()).containsExactly("Counter");
        assertThat(engine.withoutHostArrays()).containsExactly("scores");
        assertThat(engine.unsavedHostArrays()).containsExactly("flags");
        assertThat(engine.hostArrays())
                .containsExactly(new SetupStep.DefineHostArray(7, "weights", ScriptType.I32, List.of(4, 5)));
        assertThat(engine.hostArraysNotBoundAgain()).containsExactly("scores", "weights");
        assertThat(parse("print(1); // expect: 1").restoreEngine().isSame()).isTrue();
    }

    @Test
    void restoreEngineRulesAreEnforced() {
        var restore = "\n// restore: a\nvar x = 0;\n// snippet: i32\n1 // expect: 1";
        assertFails(
                "// setup: restore engine without class Lever" + restore,
                "line 1: a restore engine directive is one of class CLASS OPTIONS");
        assertFails(
                "// setup: restore engine event e: Nothing" + restore,
                "line 1: unknown parameter type 'Nothing' of a restore engine event");
        assertFails(
                "// setup: restore engine without codec Counter\n// module: a\nprint(1); // expect: 1",
                "a file with setup restore engine directives needs a restore section");
        assertFails(
                "// module: a\nprint(1); // expect: 1\n// setup: restore engine without codec Counter\n// restore: a\n"
                        + "var x = 0;",
                "line 3: a setup restore engine directive must come before every section");
    }

    /// `// setup: no round trip: REFUSAL` names how the file's end-state round trip fails (milestone 7 plan,
    /// refinement 10).
    @Test
    void readsTheNoRoundTripDirective() {
        var out = parse("// setup: no round trip: cannot save: no codec for a.B  \nprint(1); // expect: 1");
        var in = parse("print(1); // expect: 1");

        assertThat(out.noRoundTrip()).isEqualTo("cannot save: no codec for a.B");
        assertThat(in.noRoundTrip()).isNull();
    }

    @Test
    void noRoundTripRulesAreEnforced() {
        var how = "a setup no round trip directive says how the round trip fails: // setup: no round trip: REFUSAL";
        assertFails("// setup: no round trip\nprint(1); // expect: 1", "line 1: " + how);
        assertFails("// setup: no round trip:   \nprint(1); // expect: 1", "line 1: malformed setup directive");
        assertFails(
                "// setup: no round trip: a\n// setup: no round trip: b\nprint(1); // expect: 1",
                "line 2: a second setup no round trip directive");
        assertFails(
                "print(1); // expect: 1\n// setup: no round trip: a",
                "line 2: a setup no round trip directive must come before every section");
    }

    private static SetupStep.Migrate migrate(
            int line, MigrationAnswer.Action action, String target, @Nullable String newName) {
        return new SetupStep.Migrate(line, new MigrationAnswer(line, action, target, newName));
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

    /// `// snippet: RECORD` names a fixture record, whose struct the snippet must produce (milestone 4 design 8.3).
    @Test
    void aSnippetSectionMayExpectARecord() {
        var script = parse("""
                // snippet: Position
                vec3(1.0, 2.0, 3.0) // expect: Position(1.0, 2.0, 3.0)
                // snippet: Stats
                Stats { hp: 1, mana: 2 } // expect: Stats(1, 2)""");

        assertThat(script.sections())
                .extracting(section -> (Object) ((TestScript.SnippetSection) section).record())
                .containsExactly(Position.class, Stats.class);
        assertThat(script.sections())
                .extracting(section -> ((TestScript.SnippetSection) section).expected())
                .containsOnlyNulls();
    }

    /// `// snippet in MODULE: TYPE` runs the snippet in the scope of an installed module (milestone 9 design 5).
    @Test
    void aSnippetSectionMayNameTheModuleItRunsIn() {
        var script = parse("""
                // module: combat
                var hits = 1;
                // snippet in combat: i32
                hits // expect: 1
                // snippet: void
                print(1); // expect: 1""");

        assertThat(script.sections().subList(1, 3))
                .extracting(section -> ((TestScript.SnippetSection) section).module())
                .containsExactly("combat", null);
        assertFails("// snippet in: i32\n1 // expect: 1", "'// snippet in MODULE: TYPE'");
        assertFails("// snippet in combat i32\n1 // expect: 1", "'// snippet in MODULE: TYPE'");
    }

    /// A module section, a snippet's module and a fault count may name a module of a folder by its dotted name.
    @Test
    void sectionsMayNameModulesOfFolders() {
        var script = parse("""
                // expect faults: monsters.skeleton=0
                // module: monsters.skeleton
                var hits = 1;
                // snippet in monsters.skeleton: i32
                hits // expect: 1""");

        assertThat(((TestScript.ModuleSection) script.sections().getFirst()).moduleName())
                .isEqualTo("monsters.skeleton");
        assertThat(((TestScript.SnippetSection) script.sections().getLast()).module())
                .isEqualTo("monsters.skeleton");
        assertFails("// module: monsters..skeleton\nprint(1); // expect: 1", "is not a valid module name");
        assertFails("// module: monsters.fn\nprint(1); // expect: 1", "is not a valid module name");
    }

    @Test
    void snippetDirectivesMustNameAResultType() {
        assertFails("// snippet: u64\n1 // expect: 1", "a snippet directive is '// snippet: TYPE'");
        assertFails("// snippet:\n1 // expect: 1", "a snippet directive is '// snippet: TYPE'");
        assertFails("// snippet: Hero\nhero // expect: Hero", "or the simple name of a fixture record");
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
