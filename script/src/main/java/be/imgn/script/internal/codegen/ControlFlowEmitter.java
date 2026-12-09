package be.imgn.script.internal.codegen;

import be.imgn.script.internal.semantics.BoundBlock;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundIfArm;
import be.imgn.script.internal.semantics.BoundStatement;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// Emits blocks, `if` and loops, as statements and as values.
///
/// Emission follows the completion information of the bound tree (design 9.3): after a block that cannot complete
/// normally no jump is emitted, and a loop's exit label is bound only when the loop can complete normally. So the
/// generated code holds no jump that could never run and no label that nothing reaches.
final class ControlFlowEmitter {

    private final EmissionContext context;
    private final StatementEmitter statements;
    private final ExpressionEmitter expressions;

    ControlFlowEmitter(EmissionContext context, StatementEmitter statements, ExpressionEmitter expressions) {
        this.context = context;
        this.statements = statements;
        this.expressions = expressions;
    }

    /// Emits a block's statements and then its value, if it has one, which stays on the operand stack.
    void emitBlock(BoundBlock block) {
        context.slots().enterBlock();
        for (var statement : block.statements()) {
            statements.emit(statement);
        }
        var value = block.value();
        if (value != null) {
            expressions.emit(value);
        }
        context.slots().exitBlock();
    }

    /// Emits an `if` statement, or an `if` value when `elseBlock` is present and the blocks have values.
    void emitIf(List<BoundIfArm> arms, @Nullable BoundBlock elseBlock) {
        var code = context.code();
        var end = code.newLabel();
        var endIsUsed = false;
        for (var index = 0; index < arms.size(); index++) {
            var arm = arms.get(index);
            var next = code.newLabel();
            emitCondition(arm.condition());
            code.ifeq(next);
            emitBlock(arm.block());
            var isLast = index == arms.size() - 1 && elseBlock == null;
            if (arm.block().completesNormally() && !isLast) {
                code.goto_(end);
                endIsUsed = true;
            }
            code.labelBinding(next);
        }
        if (elseBlock != null) {
            emitBlock(elseBlock);
        }
        if (endIsUsed) {
            code.labelBinding(end);
        }
    }

    /// Emits a loop: the condition before each iteration, the body, then the step, which `continue` jumps to.
    void emitLoop(BoundStatement.Loop loop) {
        var code = context.code();
        var start = code.newLabel();
        var labels = new EmissionContext.LoopLabels(code.newLabel(), code.newLabel());
        context.registerLoop(loop.target(), labels);
        code.labelBinding(start);
        var condition = loop.condition();
        if (condition != null) {
            emitCondition(condition);
            code.ifeq(labels.exit());
        }
        emitBlock(loop.body());
        if (loop.body().completesNormally() || loop.target().hasReachableContinue()) {
            code.labelBinding(labels.continueLabel());
            for (var step : loop.step()) {
                statements.emit(step);
            }
            code.goto_(start);
        }
        if (loop.completesNormally()) {
            code.labelBinding(labels.exit());
        }
    }

    void emitJump(BoundStatement.Jump jump) {
        switch (jump) {
            case BoundStatement.Break breakStatement ->
                context.code().goto_(context.labelsOf(breakStatement.target()).exit());
            case BoundStatement.Continue continueStatement ->
                context.code()
                        .goto_(context.labelsOf(continueStatement.target()).continueLabel());
            case BoundStatement.Return returnStatement -> emitReturn(returnStatement);
        }
    }

    private void emitReturn(BoundStatement.Return returnStatement) {
        var value = returnStatement.value();
        if (value == null) {
            context.code().return_();
            return;
        }
        expressions.emit(value);
        context.code().return_(JvmTypes.typeKindOf(value.type()));
    }

    /// Emits a `bool` condition, which leaves 0 or 1 on the stack, attributed to the condition's line.
    private void emitCondition(BoundExpression condition) {
        context.markLine(condition.span());
        expressions.emit(condition);
    }
}
