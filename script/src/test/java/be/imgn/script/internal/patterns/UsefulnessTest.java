package be.imgn.script.internal.patterns;

import static be.imgn.script.internal.semantics.TypeFixtures.COMPASS;
import static be.imgn.script.internal.semantics.TypeFixtures.ENTITY;
import static be.imgn.script.internal.semantics.TypeFixtures.HERO;
import static be.imgn.script.internal.semantics.TypeFixtures.NAMED;
import static be.imgn.script.internal.semantics.TypeFixtures.VILLAIN;
import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Diagnostic;
import be.imgn.script.Engine;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.semantics.BoundModule;
import be.imgn.script.internal.semantics.BoundPattern;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.Checker;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.semantics.TypeFixtures;
import be.imgn.script.internal.syntax.Lexer;
import be.imgn.script.internal.syntax.Parser;
import be.imgn.script.internal.syntax.SourceSpan;
import be.imgn.script.internal.syntax.SourceText;
import be.imgn.script.internal.vm.GlobalScope;
import be.imgn.script.testsuite.fixtures.Flag;
import be.imgn.script.testsuite.fixtures.Marker;
import be.imgn.script.testsuite.fixtures.Pin;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.StringJoiner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/// The usefulness algorithm on the matrices of each type of column of milestone 4 design 4.6, the cells of Java
/// classes included: exhaustiveness (E0269 and its witness), reachability (W0004), the refutability
/// of `if let` (E0247) and the budgets (E0276). Diagnostics are described as `code message @text`, `text` being the
/// source they are reported on.
class UsefulnessTest {

    private static final GlobalScope GLOBALS = TypeFixtures.scopeDeclaring(NAMED, ENTITY, HERO, VILLAIN, COMPASS);

    /// The types the matches of these tests are on.
    private static final String TYPES = """
            struct Point { x: i32, y: i32 }
            enum Outcome { Hit { damage: i32, critical: bool }, Heal(i32), Miss }
            struct Wrapper { inner: Option<Entity?> }
            struct Bag { items: List<i32>, count: i32 }
            """;

    private static final String NOT_EXHAUSTIVE = "E0269 this 'match' does not cover every value: missing case ";

    private static final String UNREACHABLE = "W0004 unreachable pattern @";

    private static final int WIDE_ROW_LENGTH = 5_000;

    private static final int SMALL_STACK_BYTES = 128 * 1024;

    /// The alternatives of the pattern of a match too complex to check.
    private static final int NESTED_ALTERNATIVES = 30_000;

    /// The fields of the struct of a flag dispatch.
    private static final int FLAG_FIELDS = 55;

    private List<String> diagnostics = List.of();

    /// A `match` that covers every value reports nothing; one that misses a value names the first it finds.
    @ParameterizedTest
    @CsvSource(
            delimiterString = " ~ ",
            value = {
                "i32 ~ i32.min..=-1 => 1, 0 => 2, 1..=i32.max => 3 ~ ",
                "i32 ~ i32.min..0 => 1, 1..=i32.max => 3 ~ '0'",
                "i32 ~ 0 => 1, 5..=9 => 2 ~ '-2147483648'",
                "i32 ~ i32.min..=4 => 1, 6 | 7 => 2, 8..=i32.max => 3 ~ '5'",
                "i32 ~ i32.min..=i32.max => 1 ~ ",
                "bool ~ true => 1, false => 2 ~ ",
                "bool ~ false => 1 ~ 'true'",
                "Outcome ~ Hit { .. } => 1, Heal(_) => 2, Miss => 3 ~ ",
                "Outcome ~ Hit { critical: true, .. } => 1, Heal(1) => 2, Heal(_) => 3, Miss => 4 ~ "
                        + "'Outcome.Hit { critical: false, .. }'",
                "Outcome ~ Hit { damage: 0, critical: true } => 1, Heal(_) | Miss => 2 ~ "
                        + "'Outcome.Hit { damage: -2147483648, .. }'",
                "Outcome ~ Miss => 1 ~ 'Outcome.Hit { .. }'",
                "Outcome ~ Hit { .. } | Miss => 1 ~ 'Outcome.Heal(_)'",
                "Option<i32> ~ Some(_) => 1 ~ 'None'",
                "Option<i32> ~ None => 1, Some(0) => 2 ~ 'Some(-2147483648)'",
                "Result<i32, string> ~ Ok(_) => 1 ~ 'Err(_)'",
                "Result<(), string> ~ Ok() => 1, Err(_) => 2 ~ ",
                "Point ~ Point { x: 0, .. } => 1 ~ 'Point { x: -2147483648, .. }'",
                "Point ~ Point { .. } => 1 ~ ",
                "f32 ~ 0.0 => 1, 0.0..1.0 => 2 ~ '_'",
                "string ~ \"a\" => 1, \"a\"..\"z\" => 2 ~ '_'",
                "string? ~ null => 1, \"a\" => 2 ~ 'string _'",
                "string? ~ null => 1, string s => 2 ~ ",
                "Compass ~ Compass.NORTH => 1, Compass.SOUTH => 2 ~ ",
                "Compass ~ Compass.NORTH => 1 ~ 'Compass.SOUTH'",
                "Compass? ~ Compass.NORTH | Compass.SOUTH => 1 ~ 'null'",
                "Compass? ~ null => 1, Compass.SOUTH => 2 ~ 'Compass.NORTH'",
                "Entity? ~ e => 1 ~ 'null'",
                "Entity? ~ null => 1 ~ 'Entity _'",
                "Entity? ~ null | _ => 1 ~ ",
                "Entity? ~ null | Entity _ => 1 ~ ",
                "Entity ~ Hero h => 1, Entity _ => 2 ~ ",
                "Entity ~ Hero h => 1 ~ 'Entity _'",
                "Option<Entity?> ~ Some(e) => 1, None => 2 ~ ",
                "Option<Entity?> ~ Some(Entity e) => 1, None => 2 ~ 'Some(null)'",
                "Option<Entity?> ~ Some(null) => 1, None => 2 ~ 'Some(Entity _)'",
                "Wrapper ~ Wrapper { inner: Some(_) } => 1 ~ 'Wrapper { inner: None }'",
                "List<i32> ~ items => 1 ~ ",
                "Array<string> ~ _ => 1 ~ ",
                "Option<List<i32>> ~ Some(items) => 1, None => 2 ~ ",
                "Option<List<i32>> ~ None => 1 ~ 'Some(_)'",
                "Bag ~ Bag { items, count: 0 } => 1, Bag { items: _, .. } => 2 ~ ",
                "Bag ~ Bag { items, count: 0 } => 1 ~ 'Bag { count: -2147483648, .. }'",
            })
    void aMatchCoversEveryValueOrNamesAMissingOne(String type, String arms, String missing) {
        check(match(type, arms));

        assertThat(diagnostics)
                .containsExactlyElementsOf(missing == null ? List.of() : List.of(notExhaustive(missing)));
    }

    /// An arm or a top-level alternative is reported when the arms and the alternatives before it cover it; `i32`
    /// patterns are compared exactly, `f32` and `string` ones only with the same literal or range: a warning may be
    /// missed, never a false one given.
    @ParameterizedTest
    @CsvSource(
            delimiterString = " ~ ",
            value = {
                "i32 ~ 1..=5 => 1, 3 => 2, _ => 3 ~ 3",
                "i32 ~ 1..=5 => 1, 0..=9 => 2, _ => 3 ~ ",
                "i32 ~ 1..=5 => 1, 6..=9 => 2, 2..9 => 3, _ => 4 ~ 2..9",
                "bool ~ true | false | true => 1 ~ true",
                "bool ~ true => 1, false => 2, _ => 3 ~ _",
                "Outcome ~ Hit { .. } | Miss => 1, Heal(_) | Miss => 2 ~ Miss",
                "Outcome ~ _ => 1, Miss | Heal(_) => 2 ~ Miss | Heal(_)",
                "f32 ~ 0.0..1.0 => 1, 0.5 => 2, _ => 3 ~ ",
                "f32 ~ 0.5 => 1, 0.5 => 2, _ => 3 ~ 0.5",
                "f32 ~ 0.0 => 1, -0.0 => 2, _ => 3 ~ ",
                "f32 ~ f32.nan => 1, f32.nan => 2, _ => 3 ~ f32.nan",
                "string ~ \"a\"..\"z\" => 1, \"b\" => 2, _ => 3 ~ ",
                "string ~ \"a\"..\"z\" => 1, \"a\"..\"z\" => 2, _ => 3 ~ \"a\"..\"z\"",
                "Entity? ~ null => 1, _ => 2, Hero h => 3 ~ Hero h",
                "Entity ~ Hero h => 1, Hero _ => 2, _ => 3 ~ Hero _",
                "Entity ~ Hero h => 1, Named n => 2, Entity _ => 3 ~ Entity _",
                "Compass ~ Compass.NORTH => 1, Compass.SOUTH => 2, _ => 3 ~ _",
            })
    void anArmOrAlternativeThatIsCoveredIsUnreachable(String type, String arms, String unreachable) {
        check(match(type, arms));

        assertThat(diagnostics)
                .containsExactlyElementsOf(unreachable == null ? List.of() : List.of(UNREACHABLE + unreachable));
    }

    /// A guarded arm may not run when its pattern matches: it covers nothing for the arms after it nor for the
    /// exhaustiveness of the `match`, but is itself checked against the arms before it.
    @Test
    void aGuardedArmCoversNothing() {
        check(match("bool", "true if g() => 1, true => 2, false => 3, _ if g() => 4"));

        assertThat(diagnostics).containsExactly(UNREACHABLE + "_");

        check(match("bool", "true => 1, _ if g() => 2"));

        assertThat(diagnostics).containsExactly(notExhaustive("false"));
    }

    /// An arm whose pattern has an error is left out: the arms after it are checked without it, and its `match` is
    /// not checked for exhaustiveness.
    @Test
    void anArmWithAnErrorIsLeftOut() {
        check(match("i32", "\"a\" => 1, 0 => 2, 0 => 3"));

        assertThat(diagnostics)
                .containsExactly("E0210 expected a value of type 'string', found 'i32' @\"a\"", UNREACHABLE + "0");
    }

    /// An `if let` needs a pattern that can fail; milestone 3's forms are checked as their patterns.
    @ParameterizedTest
    @CsvSource(
            delimiterString = " ~ ",
            value = {
                "Point ~ Point { x, y } ~ Point",
                "Point ~ Point { x: 0, y } ~ ",
                "Option<i32> ~ Some(_) | None ~ Option<i32>",
                "Option<i32> ~ Some(_) ~ ",
                "Entity? ~ e ~ ",
                "Entity? ~ null | _ ~ Entity?",
                "Entity ~ e ~ Entity",
                "i32 ~ _ ~ i32",
                "bool ~ true | false ~ bool",
            })
    void anIfLetNeedsAPatternThatCanFail(String type, String pattern, String matchedType) {
        check(TYPES + "fn f(value: " + type + ") { if let " + pattern + " = value { } }");

        var expected = matchedType == null
                ? List.<String>of()
                : List.of("E0247 'if let' needs a pattern that can fail; this one matches every value of type '"
                        + matchedType + "' @value");
        assertThat(diagnostics).containsExactlyElementsOf(expected);
    }

    /// Alternatives that list every value, `true | false` here, are read as a wildcard: a struct of 100 such
    /// fields is checked within the budget, though its rows would number 2^100 if they were expanded.
    @Test
    void manyFieldsOfAlternativesThatCoverEverythingStayWithinTheBudget() {
        var fields = new StringJoiner(", ");
        var patterns = new StringJoiner(", ");
        for (var index = 0; index < 100; index++) {
            fields.add("f" + index + ": bool");
            patterns.add("f" + index + ": true | false");
        }
        var module = check("struct Many { " + fields + " }\n" + "fn f(m: Many) -> i32 { return match m { Many { "
                + patterns + " } => 1 }; }");

        assertThat(diagnostics).isEmpty();
        var budget = new PatternBudget();
        reanalyse(module, budget);
        assertThat(budget.spentByModule()).isLessThan(PatternBudget.PER_MATCH / 10);
    }

    /// A dispatch on flags, one arm per field of a struct of 55 `bool`s, each testing its field and ignoring the
    /// others, is checked within the budget: a default matrix shares the rows it keeps, so it is charged for them
    /// alone, not for the wildcards they carry.
    @Test
    void aFlagDispatchOverManyFieldsStaysWithinTheBudget() {
        var fields = new StringJoiner(", ");
        var arms = new StringBuilder();
        for (var index = 0; index < FLAG_FIELDS; index++) {
            fields.add("f" + index + ": bool");
            arms.append("Flags { f")
                    .append(index)
                    .append(": true, .. } => ")
                    .append(index)
                    .append(",\n");
        }
        check("struct Flags { " + fields + " }\nfn f(flags: Flags) -> i32 { return match flags {\n" + arms
                + "_ => -1 }; }");

        assertThat(diagnostics).isEmpty();
    }

    /// The rows a specialisation scans count even when it leaves no column: alternatives nested in `Some`, of
    /// literals each specialising the column it ends, are reported as too complex rather than checked in time
    /// quadratic in their number. Only the usefulness check runs, since the `match` misses no value it could find
    /// before its budget ends.
    @Test
    void nestedAlternativesOfLiteralsChargeTheRowsTheyScan() {
        var alternatives = new StringJoiner(" | ");
        for (var literal = 0; literal < NESTED_ALTERNATIVES; literal++) {
            alternatives.add(Integer.toString(literal));
        }
        check(match(
                "Option<i32>",
                "Some(" + alternatives + ") => 1, Some(i32.min..=-1) => 2, Some(" + NESTED_ALTERNATIVES
                        + "..=i32.max) => 3, Some(_) => 4"));

        assertThat(diagnostics).containsExactly("E0276 this pattern match is too complex to check; split it @x");
    }

    /// A `match` past its budget is reported on its scrutinee, alone, and is not checked; checking goes on with
    /// the next one.
    @Test
    void aMatchPastItsBudgetIsReportedAndNotChecked() {
        var module = check(alternativesOverOptions(11, "f") + "fn g(b: bool) -> i32 { return match b { true => 1 }; }");

        assertThat(diagnostics)
                .containsExactly(
                        "E0276 this pattern match is too complex to check; split it @s", notExhaustive("false"));
        assertThat(module.patterns().nodes())
                .extracting(node -> requireNonNull(module.patterns().get(node)).checked())
                .containsExactly(false, true);
    }

    /// Past the module's budget, the match that passes it is reported, and no later match is checked.
    @Test
    void matchesPastTheModuleBudgetAreReportedOnceAndNotChecked() {
        var source = alternativesOverOptions(3, "f")
                + alternativesOverOptions(3, "g")
                + alternativesOverOptions(3, "h")
                + alternativesOverOptions(3, "i");
        var module = check(source);
        assertThat(diagnostics).isEmpty();
        var spentByOne = reanalyse(module, new PatternBudget()).spentByModule() / 4;

        var reanalysed = reanalyse(module, new PatternBudget(PatternBudget.PER_MATCH, spentByOne * 2 + 1));

        assertThat(diagnostics)
                .containsExactly(
                        "E0276 the pattern matches of this module are too complex to check in total; split them @s");
        assertThat(reanalysed.results().nodes())
                .extracting(
                        node -> requireNonNull(reanalysed.results().get(node)).checked())
                .containsExactly(true, true, false, false);
    }

    /// A row as wide as the stack would not allow one recursion per column is searched with the search's own stack:
    /// a row of 5,000 `true`s against itself, on a thread with a small stack.
    @Test
    void aWideRowIsSearchedWithoutDeepeningTheThreadStack() throws InterruptedException {
        var span = SourceSpan.emptyAt(0);
        var columns = new ArrayList<Type>();
        var row = new ArrayList<BoundPattern>();
        for (var index = 0; index < WIDE_ROW_LENGTH; index++) {
            columns.add(BuiltinType.BOOL);
            row.add(new BoundPattern.BoolLiteral(true, span));
        }
        var types = new Columns(enumClass -> List.of(), javaClass -> Optional.empty());
        var unlimited = new PatternBudget(Long.MAX_VALUE / 4, Long.MAX_VALUE / 2);
        var usefulness = new Usefulness(new PatternHeads(types), types, unlimited);
        var answers = new ArrayList<Object>();
        var thread = new Thread(
                null,
                () -> answers.add(usefulness.isUseful(new PatternMatrix(columns, List.of(row)), row)),
                "small stack",
                SMALL_STACK_BYTES);
        thread.start();
        thread.join();

        assertThat(answers).containsExactly(false);
    }

    /// A column of a Java class is split into cells (design 4.6): its class's own, those of the classes its type
    /// patterns name below it, and those of the permitted subclasses of sealed classes when every one is declared.
    /// A `match` must cover every cell; the first one it misses is the witness. An open class or interface keeps a
    /// cell of its own, as does a sealed class that is not abstract, and a sealed type that permits a class the
    /// engine does not declare (`Pin` stands for a record declared as a struct).
    @ParameterizedTest
    @CsvSource(
            delimiterString = " ~ ",
            value = {
                "Entity ~ Hero h => 1, Named n => 2, Entity _ => 3 ~ ",
                "Entity ~ Hero h => 1, Named n => 2 ~ 'Entity _'",
                "Entity ~ Monster m => 1, Hero h => 2 ~ 'Entity _'",
                "Named ~ Monster m => 1 ~ 'Named _'",
                "Shape ~ Circle c => 1, Square s => 2, Triangle t => 3 ~ ",
                "Shape ~ Circle c => 1 ~ 'Square _'",
                "Shape ~ Circle _ | Square _ | Triangle _ => 1 ~ ",
                "Shape ~ Square s => 1, Circle c => 2 ~ 'Triangle _'",
                "Token ~ Coin c => 1 ~ 'Token _'",
                "Token ~ Coin c => 1, Token t => 2 ~ ",
                "Vehicle ~ Car c => 1, Raft r => 2, Yacht y => 3 ~ ",
                "Vehicle ~ Car c => 1, Boat b => 2 ~ ",
                "Vehicle ~ Car c => 1, Raft r => 2 ~ 'Yacht _'",
                "Vehicle ~ Raft r => 1, Yacht y => 2 ~ 'Car _'",
                "Marker ~ Flag f => 1 ~ 'Marker _'",
                "Hero? ~ null | Hero _ => 1 ~ ",
                "Shape? ~ null => 1, Circle c => 2, Square s => 3 ~ 'Triangle _'",
                "Shape? ~ Circle c => 1, Square s => 2, Triangle t => 3 ~ 'null'",
                "Option<Shape> ~ None => 1, Some(Circle c) => 2, Some(Square s) => 3, Some(Triangle t) => 4 ~ ",
                "Option<Entity?> ~ Some(Hero h) => 1, Some(null) => 2, None => 3 ~ 'Some(Entity _)'",
            })
    void aMatchOnAJavaClassCoversEveryCell(String type, String arms, String missing) {
        check(match(type, arms), CellFixtures.everyClass());

        assertThat(diagnostics)
                .containsExactlyElementsOf(missing == null ? List.of() : List.of(notExhaustive(missing)));
    }

    /// A sealed type that permits a class the engine does not declare keeps a cell of its own, whose witness is the
    /// sealed type: the closure stops there.
    @Test
    void anUndeclaredPermittedClassKeepsTheSealedTypesCell() {
        var arms = "Circle c => 1, Square s => 2";

        check("fn f(x: Shape) -> i32 { return match x { " + arms + " }; }", CellFixtures.shapesWithoutTriangle());

        assertThat(diagnostics).containsExactly(notExhaustive("Shape _"));
    }

    /// The fixtures' `Marker` permits the record `Pin`, which the engine declares as a struct (design 8.4): the
    /// engine's class lookup does not give it, so the closure stops at `Marker`, whose own cell a `match` must
    /// cover, with the witness `Marker _`.
    @Test
    void aPermittedStructRecordKeepsTheSealedTypesCell() {
        var engine = Engine.builder()
                .declareClass(Marker.class)
                .declareClass(Flag.class)
                .declareStruct(Pin.class)
                .build();
        var scope =
                ApiAccess.factory().runtimeOf(engine.newVm(_ -> {})).globals().scope();

        check("fn f(x: Marker) -> i32 { return match x { Flag f => 1 }; }", scope);
        var missing = diagnostics;
        check("fn f(x: Marker) -> i32 { return match x { Flag f => 1, _ => 2 }; }", scope);

        assertThat(scope.javaClasses().declaredClassOf(Pin.class)).isEmpty();
        assertThat(missing).containsExactly(notExhaustive("Marker _"));
        assertThat(diagnostics).isEmpty();
    }

    /// A type pattern is unreachable when every cell it covers or may match is covered by the arms before it. A row
    /// that only may match a cell (an interface that an unknown subclass may implement) never covers it, so a
    /// warning may be missed (`Named m` after `Named n`), never a false one given.
    @ParameterizedTest
    @CsvSource(
            delimiterString = " ~ ",
            value = {
                "Entity ~ Hero h => 1, Named n => 2, Entity _ => 3 ~ ",
                "Entity ~ Named n => 1, Monster m => 2, _ => 3 ~ Monster m",
                "Entity ~ Monster m => 1, Named n => 2, _ => 3 ~ ",
                "Entity ~ Named n => 1, Named m => 2, _ => 3 ~ ",
                "Entity ~ Hero h => 1, Monster m => 2, Entity _ => 3, Hero _ => 4 ~ Hero _",
                "Shape ~ Circle c => 1, Square s => 2, Triangle t => 3, _ => 4 ~ _",
                "Token ~ Coin c => 1, Token t => 2, _ => 3 ~ _",
                "Vehicle ~ Boat b => 1, Raft r => 2, _ => 3 ~ Raft r",
                "Vehicle ~ Raft r => 1, Yacht y => 2, Boat b => 3, _ => 4 ~ Boat b",
                "Marker ~ Flag f => 1, _ => 2 ~ ",
                "Shape ~ Circle c => 1, Named n => 2, _ => 3 ~ Named n",
                "Option<Shape> ~ Some(Circle c) => 1, Some(Circle d) => 2, _ => 3 ~ Some(Circle d)",
            })
    void aTypePatternThatIsCoveredIsUnreachable(String type, String arms, String unreachable) {
        check(match(type, arms), CellFixtures.everyClass());

        assertThat(diagnostics)
                .containsExactlyElementsOf(unreachable == null ? List.of() : List.of(UNREACHABLE + unreachable));
    }

    /// An `if let` whose type patterns cover every cell cannot fail.
    @Test
    void anIfLetOfTypePatternsCoveringEveryCellCannotFail() {
        check(
                "fn f(x: Shape) { if let Circle _ | Square _ | Triangle _ = x { } if let Circle c = x { } }",
                CellFixtures.everyClass());

        assertThat(diagnostics)
                .containsExactly("E0247 'if let' needs a pattern that can fail; this one matches every value of type "
                        + "'Shape' @x");
    }

    /// A column of an opaque type has one cell, which only a wildcard covers (design 4.6): a type pattern there
    /// covers nothing, so the rows after it are reachable and a wildcard is needed.
    @Test
    void onAnOpaqueColumnOnlyAWildcardCovers() {
        var span = SourceSpan.emptyAt(0);
        var column = List.<Type>of(TypeFixtures.OBJECT_TYPE);
        List<BoundPattern> entityRow = List.of(new BoundPattern.TypeTest(ENTITY, null, span));
        List<BoundPattern> heroRow = List.of(new BoundPattern.TypeTest(HERO, null, span));
        var types = new Columns(enumClass -> List.of(), GLOBALS.javaClasses());
        var usefulness = new Usefulness(new PatternHeads(types), types, new PatternBudget());
        var matrix = new PatternMatrix(column, List.of(entityRow));

        assertThat(usefulness.isUseful(matrix, heroRow)).isTrue();
        assertThat(usefulness.isUseful(matrix, entityRow)).isTrue();
        assertThat(usefulness.missingValue(matrix))
                .extracting(Witness::toPattern)
                .isEqualTo("_");
    }

    /// A module whose function `name` matches a struct of `fieldCount` fields of type `Option<bool>`, each with the
    /// alternatives `Some(true) | Some(false) | None`, which cost three times as much per field.

    private static String alternativesOverOptions(int fieldCount, String name) {
        var fields = new StringJoiner(", ");
        var patterns = new StringJoiner(", ");
        for (var index = 0; index < fieldCount; index++) {
            fields.add("a" + index + ": Option<bool>");
            patterns.add("a" + index + ": Some(true) | Some(false) | None");
        }
        var type = "S" + name;
        return "struct " + type + " { " + fields + " }\n"
                + "fn " + name + "(s: " + type + ") -> i32 { return match s { " + type + " { " + patterns
                + " } => 1 }; }\n";
    }

    private static String match(String type, String arms) {
        return TYPES + "fn g() -> bool { return true; }\nfn f(x: " + type + ") -> i32 { return match x { " + arms
                + " }; }";
    }

    private static String notExhaustive(String missing) {
        return NOT_EXHAUSTIVE + "'" + missing + "' @match";
    }

    private BoundModule check(String text) {
        return check(text, GLOBALS);
    }

    private BoundModule check(String text, GlobalScope scope) {
        var source = new SourceText("test.script", text);
        var bag = new DiagnosticBag(source);
        var syntax = Parser.parse(source, Lexer.tokenize(source, bag), bag);
        var module = Checker.check(syntax, "test", scope, bag);
        diagnostics = describe(bag.diagnostics(), text);
        return module;
    }

    private Reanalysis reanalyse(BoundModule module, PatternBudget budget) {
        var roots = new ArrayList<BoundStatement>(module.statements());
        for (var function : module.functions()) {
            roots.add(new BoundStatement.BlockStatement(function.body()));
        }
        var text = module.source().text();
        var bag = new DiagnosticBag(module.source());
        var results = PatternAnalysis.analyse(roots, enumClass -> List.of(), GLOBALS.javaClasses(), bag, budget);
        diagnostics = describe(bag.diagnostics(), text);
        return new Reanalysis(results, budget);
    }

    private static List<String> describe(List<Diagnostic> diagnostics, String text) {
        return diagnostics.stream()
                .map(diagnostic -> diagnostic.code() + " " + diagnostic.message() + " @"
                        + text.substring(
                                requireNonNull(diagnostic.location()).startOffset(),
                                diagnostic.location().endOffset()))
                .toList();
    }

    /// The results of analysing a module again within `budget`, which the test then inspects.
    private record Reanalysis(PatternResults results, PatternBudget budget) {

        long spentByModule() {
            return budget.spentByModule();
        }
    }
}
