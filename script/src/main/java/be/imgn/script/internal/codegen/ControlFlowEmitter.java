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
        for (var statement : block.statements()) {
            statements.emit(statement);
        }
        var value = block.value();
        if (value != null) {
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

    /// Emits an `if` statement, or an `if` value when `elseBlock` is present and the blocks have values.
    void emitIf(List<BoundIfArm> arms, @Nullable BoundBlock elseBlock) {
        var code = context.code();
        var end = code.newLabel();
        var endIsUsed = false;
        for (var index = 0; index < arms.size(); index++) {
            var arm = arms.get(index);
            var next = code.newLabel();
            emitArm(arm, next);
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

    /// Emits an arm of an `if`: its condition, which jumps to `next` when it does not hold, then its block.
    private void emitArm(BoundIfArm arm, Label next) {
        switch (arm.condition()) {
            case BoundCondition.BooleanCondition condition -> {
                emitCondition(condition.head());
                context.code().ifeq(next);
                emitBlock(arm.block());
            }
            case BoundCondition.NonNullMatch match -> emitNonNullArm(match, arm.block(), next);
            case BoundCondition.ResultMatch match -> emitResultArm(match, arm.block(), next);
            case BoundCondition.PatternMatch _ ->
                throw new IllegalStateException("an 'if let' tested by a decision tree is lowered to a lowered match");
        }
    }

    /// Emits an arm of an `if let` over a call that maps exceptions to results (milestone 3 design 6.3, 7.5): the
    /// call, whose normal path and handler each store the binding, if the arm's outcome is theirs, and jump to the
    /// arm or to `next`. The binding is declared in a block of its own, so that its slot is free again for the arms
    /// after this one.
    private void emitResultArm(BoundCondition.ResultMatch match, BoundBlock block, Label next) {
        var code = context.code();
        var slots = context.slots();
        slots.enterBlock();
        var binding = match.binding();
        if (binding != null) {
            slots.declare(binding);
        }
        var matched = code.newLabel();
        context.markLine(match.head().span());
        expressions.java().emitResultTest(match, matched, next);
        code.labelBinding(matched);
        if (binding != null) {
            slots.startScope(binding);
        }
        emitBlock(block);
        slots.exitBlock();
    }

    /// Emits an arm of an `if let` over a nullable value (milestone 3 design 4.6): the scrutinee is stored in its
    /// hidden variable, tested, and stored in the binding, whose scope is the arm's block. The two variables are
    /// declared in a block of their own, so that their slots are free again for the arms after this one.
    private void emitNonNullArm(BoundCondition.NonNullMatch match, BoundBlock block, Label next) {
        var code = context.code();
        var slots = context.slots();
        slots.enterBlock();
        context.markLine(match.head().span());
        expressions.emit(match.head());
        // Stack: the scrutinee's value, maybe null.
        var scrutineeSlot = slots.declare(match.scrutinee());
        code.astore(scrutineeSlot);
        code.aload(scrutineeSlot);
        code.ifnull(next);
        var binding = match.binding();
        if (binding != null) {
            code.aload(scrutineeSlot);
            code.astore(slots.declare(binding));
            slots.startScope(binding);
        }
        emitBlock(block);
        slots.exitBlock();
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
