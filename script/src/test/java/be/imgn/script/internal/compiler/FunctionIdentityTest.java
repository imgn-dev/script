package be.imgn.script.internal.compiler;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.runtime.FunctionIdentity;
import be.imgn.script.internal.semantics.BoundModule;
import be.imgn.script.internal.semantics.Checker;
import be.imgn.script.internal.semantics.LambdaForm;
import be.imgn.script.internal.syntax.Lexer;
import be.imgn.script.internal.syntax.Parser;
import be.imgn.script.internal.syntax.SourceText;
import be.imgn.script.internal.vm.GlobalScope;
import java.util.List;
import org.junit.jupiter.api.Test;

/// The identities of lambdas (milestone 6 design 1.6): the module, the enclosing function's identity, an ordinal
/// counted per enclosing body in source order, and a fingerprint of the lambda's canonical text.
class FunctionIdentityTest {

    private static final String SOURCE = """
            fn update(k: i32) -> i32 {
                let add = fn(x: i32) => x + k;
                let twice = fn(x: i32) => fn(y: i32) => x * y * 2;
                return add(1) + twice(2)(3);
            }
            let top = fn() => 1;
            """;

    /// The fingerprint of `update`'s first lambda in [#SOURCE]: a change to the canonical text, or to how it is
    /// hashed, changes every lambda's identity, so it is pinned here.
    private static final long GOLDEN_FINGERPRINT = 1_512_329_320_010_761_243L;

    @Test
    void theSameSourceGivesTheSameIdentities() {
        assertThat(identitiesOf(SOURCE)).isEqualTo(identitiesOf(SOURCE)).hasSize(4);
    }

    @Test
    void eachLambdaIsNumberedInItsEnclosingBodyAndNamedThroughIt() {
        var identities = identitiesOf(SOURCE);

        assertThat(identities)
                .extracting(FunctionIdentity::displayText)
                .containsExactly(
                        "update.<lambda>",
                        "update.<lambda>",
                        "update.<lambda>.<lambda>",
                        "<module initialiser>.<lambda>");
        assertThat(identities).extracting(FunctionIdentity::ordinal).containsExactly(1, 2, 1, 1);
        assertThat(identities).extracting(FunctionIdentity::module).containsOnly("test");
    }

    @Test
    void aChangedBodyChangesOnlyItsLambdasFingerprint() {
        var before = identitiesOf(SOURCE);
        var after = identitiesOf(SOURCE.replace("x + k", "x - k"));

        assertThat(after.get(0).fingerprint()).isNotEqualTo(before.get(0).fingerprint());
        assertThat(after.get(0).ordinal()).isEqualTo(before.get(0).ordinal());
        assertThat(after.subList(1, 4)).isEqualTo(before.subList(1, 4));
    }

    @Test
    void aMovedLambdaKeepsItsFingerprint() {
        var before = identitiesOf(SOURCE);
        var after = identitiesOf("\n\n// a comment\n" + SOURCE.replace("let add", "let   add"));

        assertThat(after).isEqualTo(before);
    }

    @Test
    void aLambdaInsertedBeforeAnotherShiftsItsOrdinal() {
        var before = identitiesOf(SOURCE);
        var after = identitiesOf(SOURCE.replace(
                "    let add = fn(x: i32) => x + k;\n",
                "    let first = fn() => 0;\n    let add = fn(x: i32) => x + k;\n"));

        var add = after.stream()
                .filter(identity -> identity.fingerprint() == before.getFirst().fingerprint())
                .findFirst()
                .orElseThrow();
        assertThat(add.ordinal()).isEqualTo(2);
    }

    /// The form of a lambda (milestone 6 design 2.2) is how it is compiled, not what it is: the same lambda,
    /// direct, allocating or scoped as its uses decide, keeps its identity.
    @Test
    void changingALambdasFormShiftsNoIdentity() {
        var template = """
                fn apply(f: fn(i32) -> i32) -> i32 { return f(1); }
                fn update(k: i32) -> i32 {
                    @USE@
                }
                """;
        var direct = moduleOf(template.replace("@USE@", "let add = fn(x: i32) => x + k;\nreturn add(1);"));
        var allocating = moduleOf(
                template.replace("@USE@", "let add = fn(x: i32) => x + k;\nlet other = add;\nreturn other(1);"));
        var scoped = moduleOf(template.replace("@USE@", "return apply(fn(x: i32) => x + k);"));

        assertThat(List.of(direct, allocating, scoped))
                .extracting(module -> module.lambdas().getFirst().form())
                .containsExactly(LambdaForm.DIRECT, LambdaForm.ALLOCATING, LambdaForm.SCOPED);
        assertThat(identityOf(allocating)).isEqualTo(identityOf(direct));
        assertThat(identityOf(scoped)).isEqualTo(identityOf(direct));
    }

    @Test
    void theFingerprintOfAFixedSourceIsPinned() {
        assertThat(identitiesOf(SOURCE).getFirst().fingerprint()).isEqualTo(GOLDEN_FINGERPRINT);
    }

    /// Returns the identities of the lambdas of `text`, compiled as the module `test`, in source order: those of
    /// `update` first, here.
    private static List<FunctionIdentity> identitiesOf(String text) {
        return moduleOf(text).lambdas().stream()
                .map(lambda -> CanonicalSyntax.identityOf("test", lambda))
                .toList();
    }

    private static FunctionIdentity identityOf(BoundModule module) {
        return CanonicalSyntax.identityOf("test", module.lambdas().getFirst());
    }

    /// Returns `text` bound as the module `test`, without errors.
    private static BoundModule moduleOf(String text) {
        var source = new SourceText("test.script", text);
        var bag = new DiagnosticBag(source);
        var module =
                Checker.check(Parser.parse(source, Lexer.tokenize(source, bag), bag), "test", GlobalScope.EMPTY, bag);
        assertThat(bag.hasErrors()).as("%s", bag.diagnostics()).isFalse();
        return module;
    }
}
