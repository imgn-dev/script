package be.imgn.script.internal.patterns;

import static be.imgn.script.internal.patterns.CellFixtures.CIRCLE;
import static be.imgn.script.internal.patterns.CellFixtures.ENTITY;
import static be.imgn.script.internal.patterns.CellFixtures.HERO;
import static be.imgn.script.internal.patterns.CellFixtures.MONSTER;
import static be.imgn.script.internal.patterns.CellFixtures.NAMED;
import static be.imgn.script.internal.patterns.CellFixtures.SHAPE;
import static be.imgn.script.internal.patterns.CellFixtures.SQUARE;
import static be.imgn.script.internal.patterns.CellFixtures.TRIANGLE;
import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import be.imgn.script.Diagnostic;
import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.patterns.ClauseMatrix.Clause;
import be.imgn.script.internal.patterns.ClauseMatrix.Column;
import be.imgn.script.internal.semantics.BoundExpression;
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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.StringJoiner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/// The decision trees of milestone 4 design 7.7, built by the checker for each `match` and `if let` that it checked
/// without error. Trees are described in a compact text form:
///
/// - an occurrence is `x` for the scrutinee, `x.1` for field 1 of a struct, `x@0.1` for field 1 of variant 0;
/// - `tag x {0: t, 1: u, else v}` is a tag switch (without `else`, the last case is taken untested);
/// - `x ? t : u` tests a `bool`, `x == null ? t : u` for `null`, `x is Hero ? t : u` a class, `x == NORTH ? t : u`
///   an enum constant, `x <= 5 ? t : u` a bound of a range search;
/// - `int x {1: t, else u}` and `string x {"a": t, else u}` are switches, `x in "a".."m" ? t : u` a range test;
/// - `arm0(d=x@0.0, h=x as Hero)` is a leaf with its bindings, `guard arm0() else t` a guard leaf, `fail` the
///   `else` path of an `if let`.
class DecisionTreeTest {

    private static final GlobalScope GLOBALS = TypeFixtures.scopeDeclaring(
            NAMED, ENTITY, HERO, MONSTER, SHAPE, CIRCLE, SQUARE, TRIANGLE, TypeFixtures.COMPASS);

    private static final String TYPES = """
            struct Point { x: i32, y: i32 }
            enum Outcome { Hit { damage: i32, critical: bool }, Heal(i32), Miss, Taunt(i32) }
            fn g() -> bool { return true; }
            """;

    private static final int WIDE_ROW_LENGTH = 5_000;

    private static final int SMALL_STACK_BYTES = 128 * 1024;

    /// The alternatives of the pattern of a match whose tree is too complex to build.
    private static final int NESTED_ALTERNATIVES = 32_000;

    private List<String> diagnostics = List.of();

    /// Each column type is tested as design 7.7 says: tags switch, with no default when every tag has a case;
    /// structs are taken apart without a test; `i32` literals switch, ranges search; `bool`s and `null` are tested
    /// once; enum constants are tested in arm order, the last untested when every constant is listed; `f32`
    /// patterns are binary tests; string literals switch, and the default tests the ranges.
    @ParameterizedTest
    @CsvSource(
            delimiterString = " ~ ",
            value = {
                // The example of design 7.7: `Taunt`, the last tag, needs no test.
                "Outcome ~ Hit { damage, critical: true } => 1, Hit { .. } => 2, Heal(n) => 3, Miss | Taunt(_) => 4 ~ "
                        + "tag x {0: x@0.1 ? arm0(damage=x@0.0) : arm1(), 1: arm2(n=x@1.0), 2: arm3(), 3: arm3()}",
                "Outcome ~ Heal(_) | Miss => 1, _ => 2 ~ tag x {1: arm0(), 2: arm0(), else arm1()}",
                "Point ~ Point { x: 0, y } => 1, p => 2 ~ int x.0 {0: arm0(y=x.1), else arm1(p=x)}",
                "i32 ~ 5 => 1, 1 => 2, _ => 3 ~ int x {1: arm1(), 5: arm0(), else arm2()}",
                "i32 ~ i32.min..=0 => 1, 1..=9 => 2, n => 3 ~ x <= 0 ? arm0() : x <= 9 ? arm1() : arm2(n=x)",
                "i32 ~ 3 => 1, 1..=5 => 2, _ => 3 ~ "
                        + "x <= 2 ? x <= 0 ? arm2() : arm1() : x <= 3 ? arm0() : x <= 5 ? arm1() : arm2()",
                "bool ~ true => 1, false => 2 ~ x ? arm0() : arm1()",
                "Option<i32> ~ Some(n) => n, None => 0 ~ tag x {0: arm0(n=x@0.0), 1: arm1()}",
                "Entity? ~ null => 1, e => 2 ~ x == null ? arm0() : arm1(e=x)",
                "Compass ~ Compass.SOUTH => 1, Compass.NORTH => 2 ~ x == SOUTH ? arm0() : arm1()",
                "Compass ~ Compass.SOUTH => 1, _ => 2 ~ x == SOUTH ? arm0() : arm1()",
                "Compass? ~ Compass.NORTH => 1, null => 2, _ => 3 ~ x == null ? arm1() : x == NORTH ? arm0() : arm2()",
                "f32 ~ 0.0 => 1, 0.0..1.0 => 2, f32.nan => 3, 2.5 => 4, _ => 5 ~ "
                        + "x === 0.0 ? arm0() : x in 0.0..1.0 ? arm1() : x is NaN ? arm2() : "
                        + "x == 2.5 ? arm3() : arm4()",
                "f32 ~ 0.0..1.0 => 1, 0.5 if g() => 2, _ => 3 ~ x in 0.0..1.0 ? arm0() : arm2()",
                "string ~ \"b\" => 1, \"a\"..\"m\" => 2, \"z\" => 3, _ => 4 ~ "
                        + "string x {\"b\": arm0(), \"z\": arm2(), else x in \"a\"..\"m\" ? arm1() : arm3()}",
                "string? ~ null => 1, string s => 2 ~ x == null ? arm0() : arm1(s=x)",
            })
    void eachColumnTypeIsTestedAsTheDesignSays(String type, String arms, String tree) {
        var module = check(match(type, arms));

        assertThat(diagnostics).isEmpty();
        assertThat(describe(lastTree(module))).isEqualTo(tree);
    }

    /// A type pattern is a binary test (design 7.7): on its *yes* path, the rows of supertypes lose their test and
    /// the rows of provably disjoint types are dropped; on its *no* path, the rows of subtypes are dropped. A
    /// binding takes its value cast to the tested class. In the worked example of design 4.6, `Named` may match
    /// the entities that are not heroes, so it is tested, and `Entity _` is a wildcard.
    @Test
    void typePatternsAreBinaryTests() {
        var module = check(match("Entity", "Hero h => 1, Named n => 2, Entity _ => 3"));

        assertThat(diagnostics).isEmpty();
        assertThat(describe(lastTree(module)))
                .isEqualTo("x is Hero ? arm0(h=x as Hero) : x is Named ? arm1(n=x as Named) : arm2()");
    }

    /// The type patterns of a sealed interface whose permitted classes are all declared form a complete set:
    /// once the tests leave one cell, it is taken without a test, so there is no default path.
    @Test
    void aSealedInterfaceNeedsNoDefault() {
        var module = check(match("Shape", "Circle c => 1, Square s => 2, Triangle t => 3"));

        assertThat(diagnostics).isEmpty();
        assertThat(describe(lastTree(module)))
                .isEqualTo("x is Circle ? arm0(c=x as Circle) : x is Square ? arm1(s=x as Square) : "
                        + "arm2(t=x as Triangle)");
    }

    /// A type pattern of a class that the tests on the path rule out is dropped without a test: after `Hero`, the
    /// remaining cell of `Entity` holds no hero.
    @Test
    void aTypePatternTheCellsRuleOutIsNotTested() {
        var module = check(match("Entity", "Hero h => 1, Monster m => 2, Hero _ => 3, _ => 4"));

        assertThat(diagnostics).containsExactly("W0004 unreachable pattern @Hero _");
        assertThat(describe(lastTree(module)))
                .isEqualTo("x is Hero ? arm0(h=x as Hero) : x is Monster ? arm1(m=x as Monster) : arm3()");
    }

    /// A guard is a leaf that goes on with the rows after its arm when it is `false`; the arm's other
    /// alternatives are not among them, so a guard runs at most once.
    @Test
    void aGuardGoesOnWithTheRowsAfterItsArm() {
        var module = check(match("Option<i32>", "Some(1) | Some(_) if g() => 1, Some(n) if n > 0 => 2, _ => 3"));

        assertThat(diagnostics).isEmpty();
        assertThat(describe(lastTree(module)))
                .isEqualTo("tag x {0: int x@0.0 {1: guard arm0() else guard arm1(n=x@0.0) else arm2(), "
                        + "else guard arm0() else guard arm1(n=x@0.0) else arm2()}, else arm2()}");
    }

    /// The values an `if let` pattern does not match lead to `fail`, its `else` path.
    @Test
    void anIfLetFailsOnTheValuesItsPatternMisses() {
        var module = check(TYPES + "fn f(o: Option<i32>) { if let Some(3) | Some(5) = o { } }");

        assertThat(diagnostics).isEmpty();
        assertThat(describe(lastTree(module)))
                .isEqualTo("tag x {0: int x@0.0 {3: arm0(), 5: arm0(), else fail}, " + "else fail}");
    }

    /// Milestone 3's `if let` forms are pattern matches and get a tree (milestone 4 design 7.8); a `match` or an `if
    /// let` with an error does not.
    @Test
    void onlyAMatchCheckedWithoutErrorGetsATree() {
        var module = check(TYPES + """
                fn f(e: Entity?, p: Point, b: bool) -> i32 {
                    if let x = e { return 1; }
                    if let q = p { return 2; }
                    return match b { true => 1 };
                }
                """);

        assertThat(module.patterns().nodes())
                .extracting(node -> requireNonNull(module.patterns().get(node)))
                .extracting(PatternResult::checked, result -> result.tree() == null)
                .containsExactly(tuple(true, false), tuple(true, true), tuple(true, true));
    }

    /// Building the tree charges the match's budget: a match whose check fits but whose tree does not is
    /// reported as too complex, and gets no tree.
    @Test
    void aTreePastTheBudgetIsReported() {
        var module = check(match("Outcome", "Hit { critical: true, .. } => 1, Hit { .. } => 2, _ => 3"));
        var unlimited = new PatternBudget();
        reanalyse(module, unlimited);
        var spent = unlimited.spentByModule();

        var reanalysed = reanalyse(module, new PatternBudget(spent - 1, PatternBudget.PER_MODULE));

        assertThat(diagnostics).containsExactly("E0276 this pattern match is too complex to check; split it @x");
        assertThat(reanalysed.get(reanalysed.nodes().getLast())).isEqualTo(new PatternResult(false, null));
        var fitting = reanalyse(module, new PatternBudget(spent, PatternBudget.PER_MODULE));
        assertThat(requireNonNull(fitting.get(fitting.nodes().getLast())).tree())
                .isNotNull();
    }

    /// The rows a specialisation scans count even when it leaves no column: a switch over the literals of
    /// alternatives nested in `Some`, each specialising the column it ends, is reported as too complex rather than
    /// built in time quadratic in their number. The usefulness check alone fits the budget.
    @Test
    void aSwitchOverNestedAlternativesChargesTheRowsItScans() {
        var alternatives = new StringJoiner(" | ");
        for (var literal = 0; literal < NESTED_ALTERNATIVES; literal++) {
            alternatives.add(Integer.toString(literal));
        }

        check(match("Option<i32>", "Some(" + alternatives + ") => 1, _ => 0"));

        assertThat(diagnostics).containsExactly("E0276 this pattern match is too complex to check; split it @x");
    }

    /// A row as long as the thread's stack would not allow one recursion per column gets its tree with the
    /// builder's own stack: 5,000 `bool` columns tested in turn, on a thread with a small stack.
    @Test
    void aWideRowIsBuiltWithoutDeepeningTheThreadStack() throws InterruptedException {
        var span = SourceSpan.emptyAt(0);
        var columns = new ArrayList<Column>();
        var trues = new ArrayList<BoundPattern>();
        var wildcards = new ArrayList<BoundPattern>();
        for (var index = 0; index < WIDE_ROW_LENGTH; index++) {
            columns.add(new Column(BuiltinType.BOOL, Occurrence.SCRUTINEE.field(index), null));
            trues.add(new BoundPattern.BoolLiteral(true, span));
            wildcards.add(PatternHeads.ANY);
        }
        var matrix = new ClauseMatrix(
                columns, List.of(new Clause(trues, 0, false, List.of()), new Clause(wildcards, 1, false, List.of())));
        var types = new Columns(enumClass -> List.of(), javaClass -> Optional.empty());
        var unlimited = new PatternBudget(Long.MAX_VALUE / 4, Long.MAX_VALUE / 2);
        var builder = new DecisionTreeBuilder(new PatternHeads(types), types, types.classCells(), unlimited);
        var trees = new ArrayList<DecisionTree>();
        var thread = new Thread(null, () -> trees.add(builder.build(matrix)), "small stack", SMALL_STACK_BYTES);
        thread.start();
        thread.join();

        assertThat(trees).hasSize(1);
        var depth = 0;
        DecisionTree tree = trees.getFirst();
        while (tree instanceof DecisionTree.BoolTest test) {
            assertThat(test.whenFalse()).isEqualTo(new DecisionTree.Leaf(1, List.of()));
            tree = test.whenTrue();
            depth++;
        }
        assertThat(depth).isEqualTo(WIDE_ROW_LENGTH);
        assertThat(tree).isEqualTo(new DecisionTree.Leaf(0, List.of()));
    }

    /// An occurrence resolves to the scalars of the scrutinee's layout that hold its value: a struct's fields
    /// follow each other, and a variant's fields lie in the pool slots of its sum type.
    @Test
    void anOccurrenceResolvesToTheScalarsOfItsValue() {
        var module = check("""
                struct At { x: i32, y: f32 }
                enum Shot { Hit { at: At, power: i32 }, Miss(string) }
                struct Holder { a: bool, s: Shot }
                fn f(h: Holder) -> i32 { return match h { _ => 1 }; }
                """);
        var match = (BoundExpression.MatchValue) module.patterns().nodes().getLast();
        var holder = match.scrutinee().type();
        var layouts = new Layouts();
        var shot = Occurrence.SCRUTINEE.field(1);

        assertThat(paths(layouts, holder, Occurrence.SCRUTINEE.field(0))).containsExactly("a");
        assertThat(paths(layouts, holder, shot)).containsExactly("s$tag", "s$int0", "s$int1", "s$float0", "s$ref0");
        assertThat(paths(layouts, holder, shot.variantField(0, 0))).containsExactly("s$int0", "s$float0");
        assertThat(paths(layouts, holder, shot.variantField(0, 0).field(1))).containsExactly("s$float0");
        assertThat(paths(layouts, holder, shot.variantField(0, 1))).containsExactly("s$int1");
        assertThat(paths(layouts, holder, shot.variantField(1, 0))).containsExactly("s$ref0");
    }

    private static List<String> paths(Layouts layouts, Type type, Occurrence occurrence) {
        var scalars = layouts.layoutOf(type).scalars();
        var paths = new ArrayList<String>();
        for (var index : Occurrences.scalars(layouts, type, occurrence)) {
            paths.add(scalars.get(index).path());
        }
        return paths;
    }

    private static String match(String type, String arms) {
        return TYPES + "fn f(x: " + type + ") -> i32 { return match x { " + arms + " }; }";
    }

    private static DecisionTree lastTree(BoundModule module) {
        var results = module.patterns();
        return requireNonNull(
                requireNonNull(results.get(results.nodes().getLast())).tree());
    }

    private static String describe(DecisionTree tree) {
        return switch (tree) {
            case DecisionTree.TagSwitch tags -> describeTags(tags);
            case DecisionTree.IntSwitch ints ->
                describeSwitch("int", ints.occurrence(), ints.cases(), ints.otherwise());
            case DecisionTree.StringSwitch strings ->
                describeSwitch("string", strings.occurrence(), quoted(strings.cases()), strings.otherwise());
            case DecisionTree.Leaf leaf -> leaf(leaf.arm(), leaf.bindings());
            case DecisionTree.GuardLeaf leaf ->
                "guard " + leaf(leaf.arm(), leaf.bindings()) + " else " + describe(leaf.otherwise());
            case DecisionTree.Fail _ -> "fail";
            default -> describeTest(tree);
        };
    }

    private static String describeTest(DecisionTree tree) {
        return switch (tree) {
            case DecisionTree.IntRangeTest range ->
                test(occurrence(range.occurrence()) + " <= " + range.high(), range.inside(), range.outside());
            case DecisionTree.BoolTest test -> test(occurrence(test.occurrence()), test.whenTrue(), test.whenFalse());
            case DecisionTree.NullTest test ->
                test(occurrence(test.occurrence()) + " == null", test.whenNull(), test.otherwise());
            case DecisionTree.TypeTest test ->
                test(occurrence(test.occurrence()) + " is " + test.type().scriptName(), test.yes(), test.no());
            case DecisionTree.EnumTest test ->
                test(occurrence(test.occurrence()) + " == " + test.constant(), test.yes(), test.no());
            case DecisionTree.FloatTest test ->
                test(occurrence(test.occurrence()) + describeCheck(test.check()), test.yes(), test.no());
            case DecisionTree.StringRangeTest test ->
                test(
                        occurrence(test.occurrence()) + " in \"" + test.low() + "\"" + (test.inclusive() ? "..=" : "..")
                                + "\"" + test.high() + "\"",
                        test.inside(),
                        test.outside());
            default -> throw new IllegalArgumentException("not a binary test: " + tree);
        };
    }

    private static String describeCheck(DecisionTree.FloatCheck check) {
        return switch (check) {
            case DecisionTree.FloatCheck.Equals(var value) -> " == " + value;
            case DecisionTree.FloatCheck.Identical(var value) -> " === " + value;
            case DecisionTree.FloatCheck.IsNaN _ -> " is NaN";
            case DecisionTree.FloatCheck.InRange(var low, var high, var inclusive) ->
                " in " + low + (inclusive ? "..=" : "..") + high;
        };
    }

    private static String describeTags(DecisionTree.TagSwitch tags) {
        var cases = new StringJoiner(", ", "tag " + occurrence(tags.occurrence()) + " {", "}");
        for (var tagCase : tags.cases()) {
            cases.add(tagCase.tag() + ": " + describe(tagCase.tree()));
        }
        var otherwise = tags.otherwise();
        if (otherwise != null) {
            cases.add("else " + describe(otherwise));
        }
        return cases.toString();
    }

    private static String describeSwitch(
            String kind, Occurrence occurrence, Map<?, DecisionTree> cases, DecisionTree otherwise) {
        var described = new StringJoiner(", ", kind + " " + occurrence(occurrence) + " {", "}");
        for (var entry : cases.entrySet()) {
            described.add(entry.getKey() + ": " + describe(entry.getValue()));
        }
        described.add("else " + describe(otherwise));
        return described.toString();
    }

    private static Map<String, DecisionTree> quoted(Map<String, DecisionTree> cases) {
        var quoted = new LinkedHashMap<String, DecisionTree>();
        cases.forEach((key, value) -> quoted.put("\"" + key + "\"", value));
        return quoted;
    }

    private static String test(String condition, DecisionTree yes, DecisionTree no) {
        return condition + " ? " + describe(yes) + " : " + describe(no);
    }

    private static String leaf(int arm, List<BindingSource> bindings) {
        var described = new StringJoiner(", ", "arm" + arm + "(", ")");
        for (var binding : bindings) {
            var cast = binding.cast();
            described.add(binding.local().name() + "=" + occurrence(binding.occurrence())
                    + (cast == null ? "" : " as " + cast.scriptName()));
        }
        return described.toString();
    }

    private static String occurrence(Occurrence occurrence) {
        var described = new StringBuilder("x");
        for (var step : occurrence.path()) {
            switch (step) {
                case Occurrence.StructField(var index) -> described.append('.').append(index);
                case Occurrence.VariantField(var tag, var index) ->
                    described.append('@').append(tag).append('.').append(index);
            }
        }
        return described.toString();
    }

    private BoundModule check(String text) {
        var source = new SourceText("test.script", text);
        var bag = new DiagnosticBag(source);
        var syntax = Parser.parse(source, Lexer.tokenize(source, bag), bag);
        var module = Checker.check(syntax, "test", GLOBALS, bag);
        diagnostics = describeDiagnostics(bag.diagnostics(), text);
        return module;
    }

    private PatternResults reanalyse(BoundModule module, PatternBudget budget) {
        var roots = new ArrayList<BoundStatement>(module.statements());
        for (var function : module.functions()) {
            roots.add(new BoundStatement.BlockStatement(function.body()));
        }
        var bag = new DiagnosticBag(module.source());
        var results = PatternAnalysis.analyse(roots, enumClass -> List.of(), GLOBALS.javaClasses(), bag, budget);
        diagnostics = describeDiagnostics(bag.diagnostics(), module.source().text());
        return results;
    }

    private static List<String> describeDiagnostics(List<Diagnostic> diagnostics, String text) {
        return diagnostics.stream()
                .map(diagnostic -> diagnostic.code() + " " + diagnostic.message() + " @"
                        + text.substring(
                                requireNonNull(diagnostic.location()).startOffset(),
                                diagnostic.location().endOffset()))
                .toList();
    }
}
