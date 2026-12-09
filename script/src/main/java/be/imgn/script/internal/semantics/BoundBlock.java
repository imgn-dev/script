package be.imgn.script.internal.semantics;

import be.imgn.script.internal.syntax.SourceSpan;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// A block of the bound tree.
///
/// @param statements the statements in order; a block used as a statement keeps its trailing call, block or `if` here
///     as its last statement
/// @param value the value of a block used as a value; `null` for a block used as a statement, for a block without a
///     trailing expression, and after lowering for a block whose end cannot be reached
/// @param completesNormally whether running the block can reach its end (design 4)
/// @param span the span from `{` to `}`
public record BoundBlock(
        List<BoundStatement> statements, @Nullable BoundExpression value, boolean completesNormally, SourceSpan span) {

    public BoundBlock {
        statements = List.copyOf(statements);
    }
}
