package be.imgn.script.internal.codegen;

import be.imgn.script.internal.semantics.BoundExpression;

/// Emits the code of an expression, which leaves the expression's value on the operand stack (nothing for a unit
/// expression). Dispatches by node family to the emitters of each kind of construct.
final class ExpressionEmitter {

    private final EmissionContext context;
    private final ArithmeticEmitter arithmeticEmitter;
    private final ComparisonEmitter comparisonEmitter;
    private final LogicEmitter logicEmitter;
    private final PrintEmitter printEmitter;

    ExpressionEmitter(EmissionContext context) {
        this.context = context;
        this.arithmeticEmitter = new ArithmeticEmitter(context, this);
        this.comparisonEmitter = new ComparisonEmitter(context, this);
        this.logicEmitter = new LogicEmitter(context, this);
        this.printEmitter = new PrintEmitter(context, this);
    }

    void emit(BoundExpression expression) {
        switch (expression) {
            case BoundExpression.IntegerLiteral literal -> LiteralEmitter.emitInteger(context, literal);
            case BoundExpression.FloatLiteral literal -> LiteralEmitter.emitFloat(context, literal);
            case BoundExpression.BooleanLiteral literal -> LiteralEmitter.emitBoolean(context, literal);
            case BoundExpression.StringLiteral literal -> LiteralEmitter.emitString(context, literal);
            case BoundExpression.Unary unary -> emitUnary(unary);
            case BoundExpression.Binary binary -> emitBinary(binary);
            case BoundExpression.Print print -> printEmitter.emitPrint(print);
            case BoundExpression.ErrorExpression error ->
                throw new IllegalStateException("code generation reached an erroneous expression at " + error.span());
        }
    }

    private void emitUnary(BoundExpression.Unary unary) {
        if (LogicEmitter.handles(unary.operator())) {
            logicEmitter.emitNot(unary);
        } else {
            arithmeticEmitter.emitNegation(unary);
        }
    }

    private void emitBinary(BoundExpression.Binary binary) {
        if (ArithmeticEmitter.handles(binary.operator())) {
            arithmeticEmitter.emitBinary(binary);
        } else if (ComparisonEmitter.handles(binary.operator())) {
            comparisonEmitter.emitComparison(binary);
        } else {
            logicEmitter.emitShortCircuit(binary);
        }
    }
}
