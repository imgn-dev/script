package be.imgn.script.internal.syntax;

import java.util.List;
import org.jspecify.annotations.Nullable;

/// A block: `{ statements [expression] }` (`docs/language/06-expressions.md` 6.6).
///
/// The trailing expression is the expression written last without a `;`, including a block or `if` that ends the
/// block without a `;` after it (design 5.1). It is the block's value when the block is used as a value.
///
/// @param statements the statements in order
/// @param trailingExpression the trailing expression, or `null`
/// @param span the span from `{` to `}`
public record Block(List<Statement> statements, @Nullable Expression trailingExpression, SourceSpan span) {

    public Block {
        statements = List.copyOf(statements);
    }
}
