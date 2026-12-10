package be.imgn.script.internal.lowering;

import be.imgn.script.internal.runtime.CompilerRuntime;
import be.imgn.script.internal.semantics.BoundBinaryOperator;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.BoundUnaryOperator;
import be.imgn.script.internal.semantics.BuiltinFunction;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.LocalVariable;
import be.imgn.script.internal.semantics.LocalVariable.LocalKind;
import be.imgn.script.internal.syntax.SourceSpan;
import java.util.List;

/// Builds the `f32` expressions of an operation of the built-in structs (milestone 4 design 6.2), each method one
/// `f32` operation with one rounding, or a call of the deterministic math, so that the formulas of [VectorFormulas]
/// read as the design writes them. An intermediate value read several times is stored in a hidden `let`, appended to
/// the statements this builder was given, and read from there.
final class F32Operations {

    private final List<BoundStatement> statements;
    private final SourceSpan span;

    /// Creates a builder of expressions attributed to `span`, whose hidden `let`s are appended to `statements`.
    F32Operations(List<BoundStatement> statements, SourceSpan span) {
        this.statements = statements;
        this.span = span;
    }

    BoundExpression add(BoundExpression left, BoundExpression right) {
        return binary(BoundBinaryOperator.F32_ADD, left, right);
    }

    BoundExpression subtract(BoundExpression left, BoundExpression right) {
        return binary(BoundBinaryOperator.F32_SUBTRACT, left, right);
    }

    BoundExpression multiply(BoundExpression left, BoundExpression right) {
        return binary(BoundBinaryOperator.F32_MULTIPLY, left, right);
    }

    BoundExpression divide(BoundExpression left, BoundExpression right) {
        return binary(BoundBinaryOperator.F32_DIVIDE, left, right);
    }

    BoundExpression negate(BoundExpression operand) {
        return new BoundExpression.Unary(BoundUnaryOperator.F32_NEGATE, operand, BuiltinType.F32, span, span);
    }

    /// Returns `left < right`, a `bool`.
    BoundExpression less(BoundExpression left, BoundExpression right) {
        return new BoundExpression.Binary(BoundBinaryOperator.F32_LESS, left, right, BuiltinType.BOOL, span, span);
    }

    /// Returns `left > right`, a `bool`.
    BoundExpression greater(BoundExpression left, BoundExpression right) {
        return new BoundExpression.Binary(BoundBinaryOperator.F32_GREATER, left, right, BuiltinType.BOOL, span, span);
    }

    BoundExpression literal(float value) {
        return new BoundExpression.FloatLiteral(value, span);
    }

    /// `math.sqrt(x)`.
    BoundExpression sqrt(BoundExpression x) {
        return math(CompilerRuntime.MATH_SQRT, x);
    }

    /// `math.sin(x)`.
    BoundExpression sin(BoundExpression x) {
        return math(CompilerRuntime.MATH_SIN, x);
    }

    /// `math.cos(x)`.
    BoundExpression cos(BoundExpression x) {
        return math(CompilerRuntime.MATH_COS, x);
    }

    /// `math.acos(x)`.
    BoundExpression acos(BoundExpression x) {
        return math(CompilerRuntime.MATH_ACOS, x);
    }

    /// Stores `value`, an `f32`, in a hidden `let` named `name` and returns the read of it.
    BoundExpression stored(String name, BoundExpression value) {
        var hidden = new LocalVariable(name, BuiltinType.F32, LocalKind.HIDDEN, span);
        statements.add(new BoundStatement.VariableDeclaration(hidden, value, span));
        return new BoundExpression.LocalRead(hidden, span);
    }

    private BoundExpression binary(BoundBinaryOperator operator, BoundExpression left, BoundExpression right) {
        return new BoundExpression.Binary(operator, left, right, BuiltinType.F32, span, span);
    }

    /// Returns the call of the one-argument `f32` function `member` of the deterministic math on `x`.
    private BoundExpression math(CompilerRuntime.RuntimeMember member, BoundExpression x) {
        var function = new BuiltinFunction(
                member.name(),
                null,
                List.of(BuiltinType.F32),
                BuiltinType.F32,
                false,
                new BuiltinFunction.Helper(member));
        return new BoundExpression.BuiltinCall(function, List.of(x), span);
    }
}
