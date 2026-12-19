package be.imgn.script.internal.syntax;

import java.util.List;
import org.jspecify.annotations.Nullable;

/// An expression of the syntax tree. Every node keeps its source span; operator nodes also keep the span of the
/// operator token, so that later stages can point at the operator (a trap's line, a type error's caret).
///
/// The nodes are grouped in families ([Literal], [Operation], [ControlExpression]) so that a stage can dispatch on a
/// handful of cases and leave each family to a method of its own.
public sealed interface Expression {

    SourceSpan span();

    /// A literal: its value is in the source.
    sealed interface Literal extends Expression {}

    /// A prefix or binary operator applied to operands.
    sealed interface Operation extends Expression {}

    /// A block, an `if` or a `match` used where an expression is expected.
    sealed interface ControlExpression extends Expression {}

    /// An `i32` literal, already negated when a `-` was written directly before it
    /// (`docs/language/03-lexical-structure.md` 3.3).
    record IntegerLiteral(int value, SourceSpan span) implements Literal {}

    /// An `i64` literal, written with the suffix `i64`, already negated when a `-` was written directly before it.
    record LongLiteral(long value, SourceSpan span) implements Literal {}

    record FloatLiteral(float value, SourceSpan span) implements Literal {}

    record BooleanLiteral(boolean value, SourceSpan span) implements Literal {}

    /// A string literal with its escapes decoded.
    record StringLiteral(String value, SourceSpan span) implements Literal {}

    /// The literal `null`.
    record NullLiteral(SourceSpan span) implements Literal {}

    record UnaryExpression(UnaryOperator operator, SourceSpan operatorSpan, Expression operand, SourceSpan span)
            implements Operation {}

    record BinaryExpression(
            Expression left, BinaryOperator operator, SourceSpan operatorSpan, Expression right, SourceSpan span)
            implements Operation {}

    /// `start..end`, or `start..=end` when `inclusive`. Ranges are not binary operations: they are only valid as the
    /// iterable of a `for`.
    record RangeExpression(
            Expression start, boolean inclusive, Expression end, SourceSpan operatorSpan, SourceSpan span)
            implements Operation {}

    /// A block in an expression position: `{ statements [expression] }`.
    record BlockExpression(Block block) implements ControlExpression {

        @Override
        public SourceSpan span() {
            return block.span();
        }
    }

    /// An `if` with its arms in order (`if`, then each `else if`) and its optional `else` block. A chain of `else if`
    /// is one node, not a nesting, so that a long chain does not count as deep nesting.
    record IfExpression(List<IfArm> arms, @Nullable Block elseBlock, SourceSpan span) implements ControlExpression {

        public IfExpression {
            arms = List.copyOf(arms);
        }
    }

    /// `match scrutinee { arms }` (milestone 4 design 4.4): the scrutinee is evaluated once, then the arms are tried
    /// in order. It is a control expression, like `if`, so that its arms and guards are positions of the operand
    /// stack where the `match` stands.
    record MatchExpression(Expression scrutinee, List<MatchArm> arms, SourceSpan span) implements ControlExpression {

        public MatchExpression {
            arms = List.copyOf(arms);
        }
    }

    /// One arm of a [MatchExpression]: `pattern => body` or `pattern if guard => body`. A body written as a block is a
    /// [BlockExpression].
    ///
    /// @param guard the `bool` expression after `if`, or `null` without one
    record MatchArm(Pattern pattern, @Nullable Expression guard, Expression body, SourceSpan span) {}

    /// One arm of an [IfExpression]: a condition, a `bool` expression or an `if let` pattern, and the block that runs
    /// when it holds.
    record IfArm(IfCondition condition, Block block) {}

    record NameExpression(String name, SourceSpan span) implements Expression {}

    record ParenthesizedExpression(Expression inner, SourceSpan span) implements Expression {}

    record CallExpression(Expression callee, List<Expression> arguments, SourceSpan span) implements Expression {

        public CallExpression {
            arguments = List.copyOf(arguments);
        }
    }

    /// `new Type(arguments)` (milestone 3 design 4.1): the construction of a Java class, named as a type is.
    ///
    /// @param typeName the name of the class
    /// @param typeSpan where the name is written
    record NewExpression(String typeName, SourceSpan typeSpan, List<Expression> arguments, SourceSpan span)
            implements Expression {

        public NewExpression {
            arguments = List.copyOf(arguments);
        }
    }

    /// A string with interpolations, `"hp: ${hp}"` (design 6.5): `pieces` has one more element than `parts`, and the
    /// value is the first piece, then each part followed by the next piece.
    ///
    /// @param pieceSpans where each piece is written, with the quote, `${` or `}` that bounds it: the span of its
    ///     token
    record InterpolatedString(List<String> pieces, List<SourceSpan> pieceSpans, List<Expression> parts, SourceSpan span)
            implements Expression {

        public InterpolatedString {
            pieces = List.copyOf(pieces);
            pieceSpans = List.copyOf(pieceSpans);
            parts = List.copyOf(parts);
        }
    }

    /// `Path { field: value, ... }`: the construction of a struct (milestone 4 design 1.2). The path is a name, or
    /// names separated by `.`; the initialisers are in written order.
    record ConstructionExpression(Expression path, List<FieldInitializer> initializers, SourceSpan span)
            implements Expression {

        public ConstructionExpression {
            initializers = List.copyOf(initializers);
        }
    }

    /// `[a, b, c]`, or `[]` (milestone 5 design 1.2): a list literal, whose type comes from its first element or from
    /// the type expected where it stands. The elements are in written order, which is their evaluation order.
    record ListLiteral(List<Expression> elements, SourceSpan span) implements Expression {

        public ListLiteral {
            elements = List.copyOf(elements);
        }
    }

    /// `["sword": 10, "shield": 5]`, or `[:]` (milestone 5 design 1.2): a map literal, whose key and value types come
    /// from its first entry or from the type expected where it stands. The entries are in written order, which is
    /// their evaluation order, each key before its value.
    record MapLiteral(List<MapEntry> entries, SourceSpan span) implements Expression {

        public MapLiteral {
            entries = List.copyOf(entries);
        }
    }

    /// An entry `key: value` of a [MapLiteral].
    record MapEntry(Expression key, Expression value) {}

    /// `receiver[index]` (milestone 5 design 1.3): an element of an array or a list, or the value of a key of a map.
    record IndexExpression(Expression receiver, Expression index, SourceSpan span) implements Expression {}

    /// `receiver.name`: a property, a method when called, or a member of a type or namespace (`i32.max`, design 6.3).
    record MemberAccess(Expression receiver, String name, SourceSpan nameSpan, SourceSpan span) implements Expression {}

    /// A lambda (milestone 6 design 1.2): `fn(x: i32) => x * 2`, whose body is an expression, or `fn(x: i32) -> i32
    /// { return x * 2; }`, whose body is a block, a function body. The parameter types may be left out where an
    /// expected function type gives them.
    ///
    /// @param parameters the parameters, in order
    /// @param resultType the type written after `->`, or `null`
    /// @param body the body: an expression after `=>`, or a [BlockExpression] for a block body
    /// @param blockBody whether the body is a block written without `=>`, which is a function body
    record Lambda(
            List<LambdaParameter> parameters,
            @Nullable TypeSyntax resultType,
            Expression body,
            boolean blockBody,
            SourceSpan span)
            implements Expression {

        public Lambda {
            parameters = List.copyOf(parameters);
        }
    }

    /// A parameter of a [Lambda]: a name and its type, or `null` for a type the expected function type gives.
    record LambdaParameter(
            String name, SourceSpan nameSpan, @Nullable TypeSyntax type) {}

    /// `start f(args)` (milestone 10 design 2.2): runs the coroutine function the call names at once, up to its
    /// first suspension or its end, and yields its handle. The parser takes the primary after `start` and its
    /// postfix operators up to the first call, so that `start f().done` reads the handle's member.
    ///
    /// @param call what follows `start`, which the binder requires to be a call of a coroutine function
    record StartExpression(Expression call, SourceSpan span) implements Expression {}

    /// `wait` where a value is expected (milestone 10 design 2.4), which the binder reports: `wait` is a
    /// statement.
    ///
    /// @param operand what is waited for, or `null` for `wait next`
    record WaitExpression(@Nullable Expression operand, SourceSpan span) implements Expression {}

    /// Stands for an expression that could not be parsed. Its error has already been reported (or deliberately not
    /// reported, after a lexical error), so later stages report nothing more about it.
    record ErrorExpression(SourceSpan span) implements Expression {}
}
