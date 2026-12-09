package be.imgn.script.internal.semantics;

import be.imgn.script.internal.syntax.SourceSpan;
import be.imgn.script.internal.vm.Signature.FunctionSignature;
import be.imgn.script.internal.vm.Signature.VariableSignature;
import java.util.List;

/// An expression of the bound tree: names are resolved, operators are resolved for their operand types, and every
/// expression has its type. Nodes keep the source spans the code generator needs for line numbers.
///
/// The nodes are grouped in families ([Literal], [Operation], [Invocation], [ControlValue]) so that a stage can
/// dispatch on a handful of cases and leave each family to a method of its own.
public sealed interface BoundExpression {

    Type type();

    SourceSpan span();

    /// A constant value: a literal of the source, or the folded value of a constant.
    sealed interface Literal extends BoundExpression {}

    /// An operator applied to operands.
    sealed interface Operation extends BoundExpression {}

    /// A call.
    sealed interface Invocation extends BoundExpression {}

    /// A block or an `if` used as a value.
    sealed interface ControlValue extends BoundExpression {}

    record IntegerLiteral(int value, SourceSpan span) implements Literal {

        @Override
        public Type type() {
            return BuiltinType.I32;
        }
    }

    record FloatLiteral(float value, SourceSpan span) implements Literal {

        @Override
        public Type type() {
            return BuiltinType.F32;
        }
    }

    record BooleanLiteral(boolean value, SourceSpan span) implements Literal {

        @Override
        public Type type() {
            return BuiltinType.BOOL;
        }
    }

    record StringLiteral(String value, SourceSpan span) implements Literal {

        @Override
        public Type type() {
            return BuiltinType.STRING;
        }
    }

    /// A prefix operator applied to its operand.
    ///
    /// @param operatorSpan the span of the operator token, for the line of code generated for the operator
    record Unary(
            BoundUnaryOperator operator, BoundExpression operand, Type type, SourceSpan operatorSpan, SourceSpan span)
            implements Operation {}

    /// A binary operator applied to its operands.
    ///
    /// @param operatorSpan the span of the operator token: a trap raised by the operator reports this line
    record Binary(
            BoundBinaryOperator operator,
            BoundExpression left,
            BoundExpression right,
            Type type,
            SourceSpan operatorSpan,
            SourceSpan span)
            implements Operation {}

    /// `i32(x)`, `f32(x)` or `string(x)` (design 6.2): the operand converted to the target type.
    record Conversion(BuiltinType target, BoundExpression operand, SourceSpan span) implements Operation {

        @Override
        public Type type() {
            return target;
        }
    }

    /// A call of a function of the module; its type is the function's return type.
    record Call(FunctionSymbol function, List<BoundExpression> arguments, SourceSpan span) implements Invocation {

        public Call {
            arguments = List.copyOf(arguments);
        }

        @Override
        public Type type() {
            return function.returnType();
        }
    }

    /// A call of a built-in method, property or namespace function; the receiver, if any, is the first argument.
    record BuiltinCall(BuiltinFunction function, List<BoundExpression> arguments, SourceSpan span)
            implements Invocation {

        public BuiltinCall {
            arguments = List.copyOf(arguments);
        }

        @Override
        public Type type() {
            return function.resultType();
        }
    }

    /// A string with interpolations (design 6.5): `pieces` has one more element than `parts`, whose values, of any
    /// type with a value, are converted with the rules of `string(...)`. Lowering turns it into conversions and a
    /// call of `Strings.interpolate`.
    record Interpolation(List<String> pieces, List<BoundExpression> parts, SourceSpan span) implements Operation {

        public Interpolation {
            pieces = List.copyOf(pieces);
            parts = List.copyOf(parts);
        }

        @Override
        public Type type() {
            return BuiltinType.STRING;
        }
    }

    /// A call of a host function (design 3.3); its type is the function's return type.
    ///
    /// @param path the function's path, such as `dice.roll`
    /// @param signature its signature when the module was compiled, which gives the types of the call
    record HostFunctionCall(String path, FunctionSignature signature, List<BoundExpression> arguments, SourceSpan span)
            implements Invocation {

        public HostFunctionCall {
            arguments = List.copyOf(arguments);
        }

        @Override
        public Type type() {
            return signature.returnType();
        }
    }

    /// A call of the built-in `print` function.
    record Print(BoundExpression argument, SourceSpan span) implements Invocation {

        @Override
        public Type type() {
            return BuiltinType.UNIT;
        }
    }

    /// A block used as a value: its statements run, then its trailing value is the block's value.
    record BlockValue(BoundBlock block, Type type) implements ControlValue {

        @Override
        public SourceSpan span() {
            return block.span();
        }
    }

    /// An `if` used as a value: every arm and the `else` block have a value of the `if`'s type.
    record IfValue(List<BoundIfArm> arms, BoundBlock elseBlock, Type type, SourceSpan span) implements ControlValue {

        public IfValue {
            arms = List.copyOf(arms);
        }
    }

    /// Reads a local variable.
    record LocalRead(LocalVariable variable, SourceSpan span) implements BoundExpression {

        @Override
        public Type type() {
            return variable.type();
        }
    }

    /// Reads a module variable from its cell.
    record ModuleVariableRead(ModuleVariableSymbol variable, SourceSpan span) implements BoundExpression {

        @Override
        public Type type() {
            return variable.type();
        }
    }

    /// Reads a global variable from its cell (design 3.2).
    ///
    /// @param path the variable's path, such as `character.current.MOD`
    /// @param signature its signature when the module was compiled, which gives its type
    record GlobalVariableRead(String path, VariableSignature signature, SourceSpan span) implements BoundExpression {

        @Override
        public Type type() {
            return signature.type();
        }
    }

    /// An expression that has an error; its diagnostic has been reported already.
    record ErrorExpression(SourceSpan span) implements BoundExpression {

        @Override
        public Type type() {
            return BuiltinType.ERROR;
        }
    }
}
