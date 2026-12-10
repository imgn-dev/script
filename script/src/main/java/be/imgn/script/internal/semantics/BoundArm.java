package be.imgn.script.internal.semantics;

import be.imgn.script.internal.syntax.SourceSpan;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// One arm of a bound `match` (milestone 4 design 4.4): `pattern if guard => body`.
///
/// @param pattern the arm's pattern, checked against the type of the scrutinee
/// @param guard the `bool` guard, evaluated only when the pattern matches; `null` without one
/// @param body the arm's body; a body written as an expression is the value of a block without statements
/// @param bindings the immutable variables the pattern binds, in scope in the guard and the body
/// @param span the arm, from its pattern to the end of its body
public record BoundArm(
        BoundPattern pattern,
        @Nullable BoundExpression guard,
        BoundBlock body,
        List<LocalVariable> bindings,
        SourceSpan span) {

    public BoundArm {
        bindings = List.copyOf(bindings);
    }
}
