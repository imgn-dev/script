package be.imgn.script.internal.semantics;

import be.imgn.script.internal.syntax.SourceSpan;

/// An expression of the bound tree: names are resolved, operators are resolved for their operand types, and every
/// expression has its type. Nodes keep the source spans the code generator needs for line numbers.
public sealed interface BoundExpression {

    ScriptType type();

    SourceSpan span();

    record IntegerLiteral(int value, SourceSpan span) implements BoundExpression {

        @Override
        public ScriptType type() {
            return BuiltinType.I32;
        }
    }

    record FloatLiteral(float value, SourceSpan span) implements BoundExpression {

        @Override
        public ScriptType type() {
            return BuiltinType.F32;
        }
    }

    record BooleanLiteral(boolean value, SourceSpan span) implements BoundExpression {

        @Override
        public ScriptType type() {
            return BuiltinType.BOOL;
        }
    }

    record StringLiteral(String value, SourceSpan span) implements BoundExpression {

        @Override
        public ScriptType type() {
            return BuiltinType.STRING;
        }
    }

    /// A prefix operator applied to its operand.
    ///
    /// @param operatorSpan the span of the operator token, for the line of code generated for the operator
    record Unary(
            BoundUnaryOperator operator,
            BoundExpression operand,
            ScriptType type,
            SourceSpan operatorSpan,
            SourceSpan span)
            implements BoundExpression {}

    /// A binary operator applied to its operands.
    ///
    /// @param operatorSpan the span of the operator token: a trap raised by the operator reports this line
    record Binary(
            BoundBinaryOperator operator,
            BoundExpression left,
            BoundExpression right,
            ScriptType type,
            SourceSpan operatorSpan,
            SourceSpan span)
            implements BoundExpression {}

    /// A call of the built-in `print` function.
    record Print(BoundExpression argument, SourceSpan span) implements BoundExpression {

        @Override
        public ScriptType type() {
            return BuiltinType.UNIT;
        }
    }

    /// An expression that has an error; its diagnostic has been reported already.
    record ErrorExpression(SourceSpan span) implements BoundExpression {

        @Override
        public ScriptType type() {
            return BuiltinType.ERROR;
        }
    }
}
