package be.imgn.script.internal.syntax;

import java.util.List;
import org.jspecify.annotations.Nullable;

/// `operator +(self, other: Money) -> Money { ... }` in a struct or enum body (milestone 4 design 5): the definition
/// of an operator on the declaring type, whose `self` may be either parameter.
///
/// A definition whose header has a syntax error after the operator is kept with `broken` set, so that its body is
/// still checked and its uses report nothing more.
///
/// @param operator the operator defined: `+`, `-`, `*`, `/`, `%` or `<`
/// @param operatorSpan where `operator` and the operator are written
/// @param parameters the parameters, `self` among them for a well-formed definition
/// @param returnType the declared return type, or `null` when the header is broken before it
/// @param body the body
/// @param broken whether the parameters or the return type had a syntax error, or the body was abandoned (then empty)
/// @param span the whole definition, from `operator` to the body's `}`
public record OperatorDeclaration(
        TokenKind operator,
        SourceSpan operatorSpan,
        List<FunctionDeclaration.Parameter> parameters,
        @Nullable TypeSyntax returnType,
        Block body,
        boolean broken,
        SourceSpan span) {

    public OperatorDeclaration {
        parameters = List.copyOf(parameters);
    }

    /// Returns the operator as written: `+`.
    public String symbol() {
        var text = operator.fixedText();
        return text == null ? operator.name() : text;
    }

    /// Returns this definition as the function it is, named `name`, so that it is declared and bound as one.
    public FunctionDeclaration asFunction(String name) {
        return new FunctionDeclaration(
                false, false, false, name, operatorSpan, parameters, returnType, body, broken, span);
    }

    /// Returns this definition, broken and with an empty body: what is kept of an operator whose body was abandoned.
    public OperatorDeclaration abandoned() {
        var emptyBody =
                new Block(List.of(), null, SourceSpan.emptyAt(body.span().start()));
        return new OperatorDeclaration(operator, operatorSpan, parameters, returnType, emptyBody, true, span);
    }
}
