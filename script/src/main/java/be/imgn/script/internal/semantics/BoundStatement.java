package be.imgn.script.internal.semantics;

import be.imgn.script.internal.syntax.SourceSpan;

/// A statement of the bound tree.
public sealed interface BoundStatement {

    SourceSpan span();

    record ExpressionStatement(BoundExpression expression, SourceSpan span) implements BoundStatement {}
}
