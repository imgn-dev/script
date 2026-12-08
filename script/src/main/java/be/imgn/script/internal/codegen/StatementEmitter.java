package be.imgn.script.internal.codegen;

import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.BuiltinType;

/// Emits statements. Each statement starts a new line-number entry, so stack traces and debuggers see script lines.
final class StatementEmitter {

    private final EmissionContext context;
    private final ExpressionEmitter expressions;

    StatementEmitter(EmissionContext context) {
        this.context = context;
        this.expressions = new ExpressionEmitter(context);
    }

    void emit(BoundStatement statement) {
        context.markLine(statement.span());
        switch (statement) {
            case BoundStatement.ExpressionStatement expressionStatement -> {
                expressions.emit(expressionStatement.expression());
                if (expressionStatement.expression().type() != BuiltinType.UNIT) {
                    // The statement's value is not used.
                    context.code().pop();
                }
            }
        }
    }
}
