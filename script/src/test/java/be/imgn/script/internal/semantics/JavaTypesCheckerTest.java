package be.imgn.script.internal.semantics;

import static be.imgn.script.internal.semantics.TypeFixtures.ENTITY;
import static be.imgn.script.internal.semantics.TypeFixtures.ENTITY_TYPE;
import static be.imgn.script.internal.semantics.TypeFixtures.HERO;
import static be.imgn.script.internal.semantics.TypeFixtures.HERO_TYPE;
import static be.imgn.script.internal.semantics.TypeFixtures.NAMED;
import static be.imgn.script.internal.semantics.TypeFixtures.NAMED_TYPE;
import static be.imgn.script.internal.semantics.TypeFixtures.SIBLING;
import static be.imgn.script.internal.semantics.TypeFixtures.VILLAIN;
import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Diagnostic;
import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.syntax.Lexer;
import be.imgn.script.internal.syntax.Parser;
import be.imgn.script.internal.syntax.SourceText;
import be.imgn.script.internal.vm.EngineDefinitions;
import be.imgn.script.internal.vm.GlobalScope;
import be.imgn.script.internal.vm.GlobalState;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/// Binding of the types of Java values (milestone 3 design 3): class names as types, nullable types, assignability,
/// reference equality and `if` values, against a global scope that declares [TypeFixtures]' classes. These cases
/// are bound and checked, not run; the script suite runs scripts of these types.
class JavaTypesCheckerTest {

    private static final GlobalScope GLOBALS = declaring();

    private List<Diagnostic> diagnostics = List.of();

    @Test
    void aDeclaredClassNameIsATypeAndMayBeNullable() {
        var module = check("fn f(hero: Hero, target: Entity?) -> Named { return hero; }");

        assertThat(diagnostics).isEmpty();
        var function = module.functions().getFirst().symbol();
        assertThat(function.parameterTypes()).containsExactly(HERO_TYPE, new NullableType(ENTITY_TYPE));
        assertThat(function.returnType()).isEqualTo(NAMED_TYPE);
    }

    @Test
    void aLocalOfTheClassNameDoesNotHideTheType() {
        check("fn f(entity: Entity) { let Entity = 1; let other: Entity = entity; print(Entity); }");

        assertThat(diagnostics).isEmpty();
    }

    @Test
    void aClassNameNeedsTheEngineToDeclareIt() {
        check("fn f(hero: Hero) { }", GlobalScope.EMPTY);

        assertThat(diagnostics).extracting(Diagnostic::message).containsExactly("unknown type 'Hero'");
    }

    @ParameterizedTest
    @CsvSource(
            delimiterString = " ~ ",
            value = {
                "fn f(e: Entity) -> Hero { return e; } ~ expected a value of type 'Hero', found 'Entity'",
                "fn f(h: Hero?) -> Hero { return h; } ~ expected a value of type 'Hero', found 'Hero?'",
                "fn f(h: Hero) { let v: Villain = h; } ~ expected a value of type 'Villain', found 'Hero'",
                "fn f(h: Hero) { let s: string = h; } ~ expected a value of type 'string', found 'Hero'",
                "fn f() { let h: Hero = null; } ~ expected a value of type 'Hero', found 'null'",
                "fn f(h: Hero?) { var e: Entity = h; } ~ expected a value of type 'Entity', found 'Hero?'",
                "fn f(h: Hero) { g(h); } fn g(v: Villain) { } ~ expected a value of type 'Villain', found 'Hero'"
            })
    void valuesMustBeAssignable(String text, String message) {
        check(text);

        assertThat(diagnostics).extracting(Diagnostic::message).containsExactly(message);
    }

    @Test
    void subtypesNonNullValuesAndNullAreAccepted() {
        check("""
                var last: Entity? = null;
                fn f(hero: Hero, villain: Villain?) -> Named? {
                    let entity: Entity = hero;
                    var maybe: Entity? = hero;
                    maybe = villain;
                    maybe = null;
                    last = entity;
                    g(hero, villain);
                    return maybe;
                }
                fn g(first: Entity, second: Entity?) { }
                """);

        assertThat(diagnostics).isEmpty();
    }

    @Test
    void referenceEqualityIsIdentityBetweenRelatedClassesAndANullTestOnNullables() {
        var module = check("""
                fn f(hero: Hero, entity: Entity?, named: Named) {
                    print(hero == entity);
                    print(entity != hero);
                    print(named == hero);
                    print(entity == null);
                    print(null != entity);
                }
                """);

        assertThat(diagnostics).isEmpty();
        assertThat(module.functions().getFirst().body().statements())
                .extracting(statement -> printedBinary(statement).operator())
                .containsExactly(
                        BoundBinaryOperator.REFERENCE_EQUAL,
                        BoundBinaryOperator.REFERENCE_NOT_EQUAL,
                        BoundBinaryOperator.REFERENCE_EQUAL,
                        BoundBinaryOperator.REFERENCE_EQUAL,
                        BoundBinaryOperator.REFERENCE_NOT_EQUAL);
    }

    @Test
    void nullableStringsCompareByContent() {
        var module = check("""
                fn f(first: string?, second: string) {
                    print(first == second);
                    print(second != first);
                    print(first == first);
                    print(first == null);
                }
                """);

        assertThat(diagnostics).isEmpty();
        assertThat(module.functions().getFirst().body().statements())
                .extracting(statement -> printedBinary(statement).operator())
                .containsExactly(
                        BoundBinaryOperator.NULLABLE_STRING_EQUAL,
                        BoundBinaryOperator.NULLABLE_STRING_NOT_EQUAL,
                        BoundBinaryOperator.NULLABLE_STRING_EQUAL,
                        BoundBinaryOperator.REFERENCE_EQUAL);
    }

    @ParameterizedTest
    @CsvSource(
            delimiterString = " ~ ",
            value = {
                "hero == villain ~ operator '==' cannot be applied to 'Hero' and 'Villain?'",
                "hero != sibling ~ operator '!=' cannot be applied to 'Hero' and 'Sibling'",
                "hero == null ~ operator '==' cannot be applied to 'Hero' and 'null'",
                "hero == text ~ operator '==' cannot be applied to 'Hero' and 'string'",
                "hero < hero ~ operator '<' cannot be applied to 'Hero' and 'Hero'",
                "hero + hero ~ operator '+' cannot be applied to 'Hero' and 'Hero'"
            })
    void otherOperatorsOnReferencesAreErrors(String expression, String message) {
        check("fn f(hero: Hero, villain: Villain?, sibling: Sibling, text: string) { print(" + expression + "); }");

        assertThat(diagnostics).extracting(Diagnostic::message).containsExactly(message);
    }

    @Test
    void referencesHaveNoTextForm() {
        check("""
                fn f(hero: Hero, maybe: Hero?) {
                    print(hero);
                    print(maybe);
                    print("${hero}");
                    print(string(hero));
                }
                """);

        assertThat(diagnostics)
                .extracting(Diagnostic::message)
                .containsExactly(
                        "cannot print a value of type 'Hero'",
                        "cannot print a value of type 'Hero?'",
                        "cannot convert 'Hero' to 'string'",
                        "cannot convert 'Hero' to 'string'");
    }

    @Test
    void anIfValueHasTheWidestTypeOfItsBranches() {
        var module = check("""
                fn f(flag: bool, hero: Hero, entity: Entity, maybe: Hero?) {
                    let first = if flag { hero } else { entity };
                    let second = if flag { maybe } else if !flag { null } else { hero };
                }
                """);

        assertThat(diagnostics).isEmpty();
        assertThat(module.functions().getFirst().body().statements())
                .extracting(statement -> ((BoundStatement.VariableDeclaration) statement)
                        .variable()
                        .type())
                .containsExactly(ENTITY_TYPE, new NullableType(HERO_TYPE));
    }

    @Test
    void anIfValueOverSiblingClassesHasNoType() {
        check("fn f(flag: bool, hero: Hero, villain: Villain) { let e = if flag { hero } else { villain }; }");

        assertThat(diagnostics)
                .extracting(Diagnostic::message)
                .containsExactly("'if' branches have different types: 'Hero' and 'Villain'");
    }

    @Test
    void aSnippetResultMayBeOfASubtypeOfTheExpectedType() {
        checkSnippet("let hero: Hero? = null; hero", new NullableType(ENTITY_TYPE));
        assertThat(diagnostics).isEmpty();

        checkSnippet("null", new NullableType(BuiltinType.STRING));
        assertThat(diagnostics).isEmpty();

        checkSnippet("let hero: Hero? = null; hero", ENTITY_TYPE);
        assertThat(diagnostics)
                .extracting(Diagnostic::message)
                .containsExactly("the snippet must produce a value of type 'Entity' but produces 'Hero?'");
    }

    private static BoundExpression.Binary printedBinary(BoundStatement statement) {
        var print = (BoundExpression.Print) ((BoundStatement.ExpressionStatement) statement).expression();
        return (BoundExpression.Binary) print.argument();
    }

    private static GlobalScope declaring() {
        var definitions = new EngineDefinitions.Builder();
        for (var declaredClass : List.of(NAMED, ENTITY, HERO, VILLAIN, SIBLING)) {
            definitions.declareClass(declaredClass);
        }
        return new GlobalState(definitions.build()).scope();
    }

    private BoundModule check(String text) {
        return check(text, GLOBALS);
    }

    private BoundModule check(String text, GlobalScope globals) {
        var source = new SourceText("test.script", text);
        var bag = new DiagnosticBag(source);
        var syntax = Parser.parse(source, Lexer.tokenize(source, bag), bag);
        var module = Checker.check(syntax, "test", globals, bag);
        diagnostics = bag.diagnostics();
        return module;
    }

    private void checkSnippet(String text, Type expected) {
        var source = new SourceText("<snippet>", text);
        var bag = new DiagnosticBag(source);
        var syntax = Parser.parseSnippet(source, Lexer.tokenize(source, bag), bag);
        Checker.checkSnippet(syntax, ExpectedResult.of(expected), GLOBALS, bag);
        diagnostics = bag.diagnostics();
    }
}
