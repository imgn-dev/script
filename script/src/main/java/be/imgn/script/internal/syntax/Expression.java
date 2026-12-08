package be.imgn.script.internal.syntax;

import java.util.List;

/// An expression of the syntax tree. Every node keeps its source span; operator nodes also keep the span of the
/// operator token, so that later stages can point at the operator (a trap's line, a type error's caret).
public sealed interface Expression {

    SourceSpan span();

    /// An `i32` literal, already negated when a `-` was written directly before it (LANGUAGE.md 3.3).
    record IntegerLiteral(int value, SourceSpan span) implements Expression {}

    record FloatLiteral(float value, SourceSpan span) implements Expression {}

    record BooleanLiteral(boolean value, SourceSpan span) implements Expression {}

    /// A string literal with its escapes decoded.
    record StringLiteral(String value, SourceSpan span) implements Expression {}

    record NameExpression(String name, SourceSpan span) implements Expression {}

    record ParenthesizedExpression(Expression inner, SourceSpan span) implements Expression {}

    record UnaryExpression(UnaryOperator operator, SourceSpan operatorSpan, Expression operand, SourceSpan span)
            implements Expression {}

    record BinaryExpression(
            Expression left, BinaryOperator operator, SourceSpan operatorSpan, Expression right, SourceSpan span)
            implements Expression {}

    record CallExpression(Expression callee, List<Expression> arguments, SourceSpan span) implements Expression {

        public CallExpression {
            arguments = List.copyOf(arguments);
        }
    }

    /// Stands for an expression that could not be parsed. Its error has already been reported (or deliberately not
    /// reported, after a lexical error), so later stages report nothing more about it.
    record ErrorExpression(SourceSpan span) implements Expression {}
}
