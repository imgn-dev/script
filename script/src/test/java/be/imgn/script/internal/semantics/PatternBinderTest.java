package be.imgn.script.internal.semantics;

import static be.imgn.script.internal.semantics.TypeFixtures.COMPASS;
import static be.imgn.script.internal.semantics.TypeFixtures.ENTITY;
import static be.imgn.script.internal.semantics.TypeFixtures.HERO;
import static be.imgn.script.internal.semantics.TypeFixtures.NAMED;
import static be.imgn.script.internal.semantics.TypeFixtures.SIBLING;
import static be.imgn.script.internal.semantics.TypeFixtures.VILLAIN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import be.imgn.script.Diagnostic;
import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.syntax.Lexer;
import be.imgn.script.internal.syntax.Parser;
import be.imgn.script.internal.syntax.SourceText;
import be.imgn.script.internal.vm.GlobalScope;
import java.util.List;
import java.util.StringJoiner;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/// The binding of `match` and of the patterns that do not take a value apart (milestone 4 design 4.2 to 4.4).
class PatternBinderTest {

    private static final GlobalScope GLOBALS =
            TypeFixtures.scopeDeclaring(NAMED, ENTITY, HERO, VILLAIN, SIBLING, COMPASS);

    private List<Diagnostic> diagnostics = List.of();

    /// Each row of design 4.2 without structure binds against the scrutinee's type; at the top of a pattern on a
    /// nullable value, `_` and a name match only non-null values (design 4.3).
    @ParameterizedTest
    @CsvSource(
            delimiterString = " ~ ",
            value = {
                "i32 ~ 42 ~ i32 42",
                "i32 ~ -2147483648 ~ i32 -2147483648",
                "i32 ~ i32.max ~ i32 2147483647",
                "i32 ~ -i32.min ~ i32 -2147483648",
                "i32 ~ 1..5 ~ i32 1..=4",
                "i32 ~ 1..=5 ~ i32 1..=5",
                "i32 ~ i32.min..i32.max ~ i32 -2147483648..=2147483646",
                "f32 ~ -0.0 ~ f32 -0.0",
                "f32 ~ f32.nan ~ f32 NaN",
                "f32 ~ -f32.infinity ~ f32 -Infinity",
                "f32 ~ 0.0..1.0 ~ f32 0.0..1.0",
                "f32 ~ -1.0..=f32.max ~ f32 -1.0..=3.4028235E38",
                "bool ~ true ~ bool true",
                "string ~ \"north\" ~ string north",
                "string? ~ \"north\" ~ string north",
                "string? ~ \"a\"..=\"m\" ~ string a..=m",
                "string? ~ null ~ null",
                "string? ~ string s ~ string s: string",
                "string? ~ string _ ~ string _",
                "Entity ~ Hero hero ~ Hero hero: Hero",
                "Entity? ~ Hero _ ~ Hero _",
                "Named ~ Entity entity ~ Entity entity: Entity",
                "Named ~ Sibling _ ~ Sibling _",
                "Compass ~ Compass.NORTH ~ Compass.NORTH",
                "Compass? ~ Compass.SOUTH ~ Compass.SOUTH",
                "i32 ~ 1 | 2 | 3 ~ i32 1 | i32 2 | i32 3",
                "i32 ~ _ ~ _",
                "Entity? ~ _ ~ _ non-null",
                "i32 ~ n ~ n: i32",
                "Entity? ~ e ~ e: Entity non-null",
                "Entity? ~ null | _ ~ null | _ non-null"
            })
    void aPatternIsBoundAgainstTheTypeOfTheScrutinee(String type, String pattern, String bound) {
        var module = check("fn f(x: " + type + ") { match x { " + pattern + " => {} _ => {} } }");

        assertThat(diagnostics).isEmpty();
        assertThat(describe(firstArm(module).pattern())).isEqualTo(bound);
    }

    /// The bindings of a pattern are immutable locals in scope in the guard and the body of their arm only.
    @Test
    void theBindingsOfAnArmAreInScopeInItsGuardAndBody() {
        var module = check("""
                fn f(x: Entity?) {
                    match x {
                        e if { let guarded: Entity = e; true } => { let kept: Entity = e; }
                        _ => {}
                    }
                    print(e);
                }
                """);

        assertThat(diagnostics).extracting(Diagnostic::message).containsExactly("unknown name 'e'");
        var arm = firstArm(module);
        assertThat(arm.bindings()).singleElement().satisfies(binding -> {
            assertThat(binding.name()).isEqualTo("e");
            assertThat(binding.type()).isEqualTo(TypeFixtures.ENTITY_TYPE);
            assertThat(binding.kind()).isEqualTo(LocalVariable.LocalKind.LET);
        });
        assertThat(arm.guard()).isNotNull();
    }

    /// Every alternative binds the same variable, so that every path to the arm stores into one local.
    @Test
    void theAlternativesOfAPatternBindTheSameVariables() {
        var module = check("fn f(x: i32) { match x { a | a => {} } }");

        assertThat(diagnostics).isEmpty();
        var arm = firstArm(module);
        var alternatives = (BoundPattern.Alternatives) arm.pattern();
        assertThat(alternatives.alternatives())
                .allSatisfy(alternative -> assertThat(((BoundPattern.Binding) alternative).local())
                        .isSameAs(arm.bindings().getFirst()));
    }

    /// A `match` used as a value has the type of its arms, ignoring those of type `never`; they give each other their
    /// expected type, as the branches of an `if` do.
    @Test
    void aMatchValueTakesTheTypeOfItsArmsThatComplete() {
        var module = check("""
                fn f(x: i32) -> i32 {
                    let a = match x { 0 => "zero", _ => { return 1; } };
                    let b = match x { 0 => None, _ => Some(x) };
                    let c = match x { _ => { return 2; } };
                }
                """);

        assertThat(diagnostics).isEmpty();
        assertThat(module.functions().getFirst().body().statements())
                .extracting(statement -> ((BoundStatement.VariableDeclaration) statement)
                        .variable()
                        .type()
                        .displayName())
                .containsExactly("string", "Option<i32>", "never");
    }

    /// A `match` statement completes normally only through an arm that does.
    @Test
    void aMatchStatementCompletesThroughItsArms() {
        var module = check("""
                fn f(x: i32) -> i32 {
                    match x {
                        0 if { return 0; } => { print("unreachable"); }
                        _ => { return 1; }
                    }
                }
                """);

        assertThat(diagnostics).isEmpty();
        assertThat(module.functions().getFirst().body().completesNormally()).isFalse();
    }

    /// A scrutinee with an error gives its patterns the error type: they report nothing more, and their bindings
    /// neither.
    @Test
    void thePatternsOfAnErroneousScrutineeReportNothing() {
        check("fn f() { match missing { 1 => {} \"a\"..\"b\" => {} Hero h => {} Compass.UP => {} n => { n.x(); } } }");

        assertThat(diagnostics).extracting(Diagnostic::message).containsExactly("unknown name 'missing'");
    }

    /// A pattern with an error is invalid, and the names it would bind are variables of the error type.
    @Test
    void anErroneousPatternIsInvalidAndItsNamesHaveTheErrorType() {
        var module = check("fn f(x: i32) { match x { Hero h => { h.name(); } _ => {} } }");

        assertThat(diagnostics)
                .extracting(Diagnostic::code, Diagnostic::message)
                .containsExactly(tuple("E0210", "expected a value of type 'Hero', found 'i32'"));
        var arm = firstArm(module);
        assertThat(arm.pattern()).isInstanceOf(BoundPattern.Invalid.class);
        assertThat(arm.bindings()).extracting(LocalVariable::type).containsExactly(BuiltinType.ERROR);
    }

    /// An enum constant that the class's declaration hides, or a static field that is not an enum constant, is not
    /// a constant of the enum.
    @Test
    void onlyTheVisibleEnumConstantsAreConstantPatterns() {
        check("fn f(c: Compass) { match c { Compass.DEFAULT => {} _ => {} } }");

        assertThat(diagnostics).extracting(Diagnostic::message).containsExactly("'Compass' has no member 'DEFAULT'");
    }

    /// Two classes are disjoint unless one extends the other; a final class is disjoint from an interface it does
    /// not implement; an interface and a class that is not final never are (milestone 4 design 7.7).
    @ParameterizedTest
    @CsvSource({
        "java.lang.Integer, java.lang.String, true",
        "java.lang.Number, java.lang.Integer, false",
        "java.lang.String, java.lang.Runnable, true",
        "java.lang.Thread, java.lang.Runnable, false",
        "java.lang.Number, java.lang.Runnable, false",
        "java.lang.Runnable, java.lang.Comparable, false",
        "java.util.concurrent.TimeUnit, java.lang.Runnable, true",
        "java.lang.Runtime$Version, java.lang.Runnable, true"
    })
    void classesAreProvablyDisjointByDesignRules(Class<?> first, Class<?> second, boolean disjoint) {
        assertThat(TypeRelations.provablyDisjoint(first, second)).isEqualTo(disjoint);
        assertThat(TypeRelations.provablyDisjoint(second, first)).isEqualTo(disjoint);
    }

    private static BoundArm firstArm(BoundModule module) {
        var match = (BoundStatement.MatchStatement)
                module.functions().getFirst().body().statements().getFirst();
        return match.arms().getFirst();
    }

    /// Describes a bound pattern: what it tests, and the name and type of what it binds.
    private static String describe(BoundPattern pattern) {
        return switch (pattern) {
            case BoundPattern.Wildcard wildcard -> wildcard.nonNull() ? "_ non-null" : "_";
            case BoundPattern.Binding binding ->
                binding.local().name() + ": " + binding.local().type().displayName()
                        + (binding.nonNull() ? " non-null" : "");
            case BoundPattern.Value value -> describeValue(value);
            case BoundPattern.TypeTest test -> test.type().scriptName() + " " + describeBinding(test.binding());
            case BoundPattern.NonNullString string -> "string " + describeBinding(string.binding());
            case BoundPattern.EnumConstant constant -> constant.enumClass().scriptName() + "." + constant.constant();
            case BoundPattern.Alternatives alternatives -> {
                var joiner = new StringJoiner(" | ");
                alternatives.alternatives().forEach(alternative -> joiner.add(describe(alternative)));
                yield joiner.toString();
            }
            case BoundPattern.Invalid _ -> "invalid";
        };
    }

    private static String describeValue(BoundPattern.Value value) {
        return switch (value) {
            case BoundPattern.IntLiteral literal -> "i32 " + literal.value();
            case BoundPattern.FloatLiteral literal -> "f32 " + literal.value();
            case BoundPattern.BoolLiteral literal -> "bool " + literal.value();
            case BoundPattern.StringLiteral literal -> "string " + literal.value();
            case BoundPattern.IntRange range -> "i32 " + range.low() + "..=" + range.high();
            case BoundPattern.FloatRange range ->
                "f32 " + range.low() + (range.inclusive() ? "..=" : "..") + range.high();
            case BoundPattern.StringRange range ->
                "string " + range.low() + (range.inclusive() ? "..=" : "..") + range.high();
            case BoundPattern.Null _ -> "null";
        };
    }

    private static String describeBinding(@Nullable LocalVariable binding) {
        return binding == null ? "_" : binding.name() + ": " + binding.type().displayName();
    }

    private BoundModule check(String text) {
        var source = new SourceText("test.script", text);
        var bag = new DiagnosticBag(source);
        var syntax = Parser.parse(source, Lexer.tokenize(source, bag), bag);
        var module = Checker.check(syntax, "test", GLOBALS, bag);
        diagnostics = bag.diagnostics();
        return module;
    }
}
