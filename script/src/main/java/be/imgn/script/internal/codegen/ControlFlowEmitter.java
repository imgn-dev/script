package be.imgn.script.internal.codegen;

import be.imgn.script.internal.semantics.BoundBlock;
import be.imgn.script.internal.semantics.BoundCondition;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundIfArm;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.LoopJumps;
import java.lang.classfile.Label;
import java.lang.classfile.instruction.SwitchCase;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// Emits blocks, `if` and loops, as statements and as values, and the switches of lowering (milestone 4 design 7.5).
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
        statements.emitAll(block.statements());
        var value = block.value();
        if (value != null) {
            expressions.emit(value);
        }
        context.slots().exitBlock();
    }

    /// Emits `body`, a snippet's, as [#emitBlock] does, its trailing value attributed to its own line, as a statement
    /// is: a debugger stops at it by its line (milestone 9 design 7).
    void emitSnippetBody(BoundBlock body) {
        context.slots().enterBlock();
        statements.emitAll(body.statements());
        var value = body.value();
        if (value != null) {
            context.markLine(value.span());
            expressions.emit(value);
        }
        context.slots().exitBlock();
    }

    /// Emits a switch value as a `tableswitch` on its selector: each case but the last has its label, and the last
    /// is the default, so that no path of the switch is dead code. Each case leaves its value on the stack and
    /// jumps to the end, but the last, which falls through to it.
    void emitSwitch(BoundExpression.SwitchValue switchValue) {
        var code = context.code();
        var cases = switchValue.cases();
        var lastIndex = cases.size() - 1;
        var labels = new ArrayList<Label>();
        var switchCases = new ArrayList<SwitchCase>();
        for (var index = 0; index < lastIndex; index++) {
            var label = code.newLabel();
            labels.add(label);
            switchCases.add(SwitchCase.of(index, label));
        }
        var lastCase = code.newLabel();
        labels.add(lastCase);
        var end = code.newLabel();
        expressions.emit(switchValue.selector());
        // Stack: selector, which the switch consumes; each case then pushes its value.
        code.tableswitch(0, lastIndex - 1, lastCase, switchCases);
        for (var index = 0; index <= lastIndex; index++) {
            code.labelBinding(labels.get(index));
            expressions.emit(cases.get(index));
            if (index < lastIndex) {
                code.goto_(end);
            }
        }
        code.labelBinding(end);
    }

    /// Emits an `if` statement, each heavy arm charged at its head in a metered compile.
    void emitIfStatement(BoundStatement.If ifStatement) {
        emitIf(ifStatement.arms(), ifStatement.elseBlock(), true);
    }

    /// Emits an `if` value: `elseBlock` is present and the blocks have values.
    void emitIf(List<BoundIfArm> arms, @Nullable BoundBlock elseBlock) {
        emitIf(arms, elseBlock, false);
    }

    /// Emits an `if`; with `charged`, each heavy arm charges the meter at its head.
    private void emitIf(List<BoundIfArm> arms, @Nullable BoundBlock elseBlock, boolean charged) {
        var code = context.code();
        var end = code.newLabel();
        var endIsUsed = false;
        for (var index = 0; index < arms.size(); index++) {
            var arm = arms.get(index);
            var next = code.newLabel();
            emitArm(arm, next, charged);
            var isLast = index == arms.size() - 1 && elseBlock == null;
            if (arm.block().completesNormally() && !isLast) {
                code.goto_(end);
                endIsUsed = true;
            }
            code.labelBinding(next);
        }
        if (elseBlock != null) {
            if (charged) {
                context.chargeBranch(elseBlock);
            }
            emitBlock(elseBlock);
        }
        if (endIsUsed) {
            code.labelBinding(end);
        }
    }

    /// Emits an arm of an `if`: its condition, which jumps to `next` when it does not hold, then its block.
    private void emitArm(BoundIfArm arm, Label next, boolean charged) {
        switch (arm.condition()) {
            case BoundCondition.BooleanCondition condition -> {
                emitCondition(condition.head());
                context.code().ifeq(next);
                if (charged) {
                    context.chargeBranch(arm.block());
                }
                emitBlock(arm.block());
            }
            case BoundCondition.PatternMatch _ ->
                throw new IllegalStateException("an 'if let' tested by a decision tree is lowered to a lowered match");
        }
    }

    /// Emits a loop: the condition before each iteration, the body, then the step, which `continue` jumps to.
    void emitLoop(BoundStatement.Loop loop) {
        var code = context.code();
        var start = code.newLabel();
        var labels = new EmissionContext.LoopLabels(
                code.newLabel(),
                code.newLabel(),
                CleanupHandlerEmitter.slotsLeftBy(context.slots(), loop),
                context.slots().blockDepth());
        context.registerLoop(loop.target(), labels);
        var chunks = context.chargeLoop(loop, loop.body(), rangeIterations(loop.range()));
        code.labelBinding(start);
        var condition = loop.condition();
        if (condition != null) {
            emitCondition(condition);
            code.ifeq(labels.exit());
        }
        if (chunks != null) {
            chunks.count(code);
            context.startChunks(chunks);
        }
        emitBlock(loop.body());
        if (chunks != null) {
            context.endChunks();
        }
        if (loop.body().completesNormally() || hasContinue(loop)) {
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

    /// Returns what pushes the iterations of a range loop as a `long`, once its variable and end are set: its end
    /// less its variable, plus one when the end is included; `null` for a loop without a range, whose iterations
    /// are not known when it starts.
    private @Nullable Runnable rangeIterations(BoundStatement.@Nullable LoopRange range) {
        if (range == null) {
            return null;
        }
        var code = context.code();
        var slots = context.slots();
        return () -> {
            code.iload(slots.slotOf(range.end()));
            code.i2l();
            code.iload(slots.slotOf(range.variable()));
            code.i2l();
            // Stack: end, variable, as longs.
            code.lsub();
            if (range.inclusive()) {
                code.lconst_1();
                code.ladd();
            }
        };
    }

    /// Returns whether the body of `loop` holds a `continue` of it. The checker records one it can reach, but a
    /// `continue` only in an arm of a `match` that no pattern reaches is gone from the lowered body.
    private static boolean hasContinue(BoundStatement.Loop loop) {
        return loop.target().hasReachableContinue() && LoopJumps.continues(loop.body(), loop.target());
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

    /// Emits a `return`; a metered method gives back its depth once the value is computed, and its calls returned.
    private void emitReturn(BoundStatement.Return returnStatement) {
        var value = returnStatement.value();
        var resumeMethod = context.resumeMethod();
        if (resumeMethod != null) {
            // A coroutine's result goes into its frame (milestone 10 design 4.6): the first scalar from the stack,
            // the others from the return registers, which the lowered `return` wrote.
            if (value != null) {
                resumeMethod.emitResult(value, expressions);
            }
            resumeMethod.emitFinish();
        } else if (value == null) {
            context.leaveMeter();
            context.code().return_();
        } else {
            expressions.emit(value);
            context.leaveMeter();
            context.code().return_(JvmTypes.typeKindOf(value.type()));
        }
        context.returned();
    }

    /// Emits a `bool` condition, which leaves 0 or 1 on the stack, attributed to the condition's line.
    private void emitCondition(BoundExpression condition) {
        context.markLine(condition.span());
        expressions.emit(condition);
    }
}
