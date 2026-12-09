package be.imgn.script.internal.semantics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.syntax.Lexer;
import be.imgn.script.internal.syntax.Parser;
import be.imgn.script.internal.syntax.SourceText;
import org.junit.jupiter.api.Test;

/// The invariants the bound conditions check themselves.
class BoundConditionTest {

    /// The handler of a mapped call is emitted around the head itself (milestone 3 design 7.5), so the head of a
    /// `ResultMatch` is always a Java call or construction that maps exceptions to results.
    @Test
    void theHeadOfAResultMatchIsAMappedJavaCall() {
        var function = bind("""
                fn f(lookup: Lookup) {
                    if let Ok(box) = lookup.find(1) { }
                    lookup.pick(1);
                }
                """);
        var ifStatement = (BoundStatement.If) function.body().statements().getFirst();
        var match = (BoundCondition.ResultMatch) ifStatement.arms().getFirst().condition();
        var unmappedCall = ((BoundStatement.ExpressionStatement)
                        function.body().statements().get(1))
                .expression();
        var literal = new BoundExpression.IntegerLiteral(1, match.head().span());

        assertThat(match.withHead(match.head())).isEqualTo(match);
        for (var head : new BoundExpression[] {literal, unmappedCall}) {
            assertThatThrownBy(() -> match.withHead(head))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageStartingWith("the head of a result match must be a mapped Java call: ");
        }
    }

    private static BoundFunction bind(String text) {
        var source = new SourceText("test.script", text);
        var bag = new DiagnosticBag(source);
        var module = Checker.check(
                Parser.parse(source, Lexer.tokenize(source, bag), bag), "test", MemberFixtures.mappingScope(), bag);
        assertThat(bag.hasErrors()).isFalse();
        return module.functions().getFirst();
    }
}
