package be.imgn.script.internal.syntax;

/// A statement of the syntax tree.
public sealed interface Statement {

    SourceSpan span();

    /// An expression followed by `;`.
    record ExpressionStatement(Expression expression, SourceSpan span) implements Statement {}
}
