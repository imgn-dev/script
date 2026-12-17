package be.imgn.script.internal.lowering;

import be.imgn.script.internal.semantics.BoundBlock;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundIfArm;
import be.imgn.script.internal.semantics.BoundModule;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.BuiltinFunction;
import be.imgn.script.internal.semantics.ExpressionCompletion;
import be.imgn.script.internal.semantics.Operands;
import be.imgn.script.internal.semantics.ScalarPlace;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// Walks a lowered tree as the emitter evaluates it, knowing at each node whether something may be pending on the
/// operand stack under it, and records every needy node (milestone 4 design 7.5) found where something may be: a Java
/// call or construction that maps exceptions to results, the call of a materialised call included, or a loop.
///
/// A node is *pending* when the emitter may have pushed a value it has not consumed yet before evaluating it: an
/// operand after the first of an operation, any operand of an operation that pushes a constant first (`print`, `new`,
/// the random generator, a long interpolation's array, a module or global variable's cell, a Java field's receiver),
/// or anything inside a node that is pending. A condition, a branch, a guard and a block's statements run on the
/// stack of the node they belong to.
final class StackDepthWalker {

    private final List<String> violations = new ArrayList<>();
    private int needyNodes;

    /// Walks every function body and the module initialiser of `module`, a lowered module.
    void module(BoundModule module) {
        for (var function : module.functions()) {
            block(function.body(), false);
        }
        statements(module.statements(), false);
    }

    /// Returns a description of each needy node found where something may be pending under it.
    List<String> violations() {
        return violations;
    }

    /// Returns how many needy nodes the walk met.
    int needyNodes() {
        return needyNodes;
    }

    private void block(BoundBlock block, boolean pending) {
        statements(block.statements(), pending);
        optional(block.value(), pending);
    }

    private void statements(List<BoundStatement> statements, boolean pending) {
        for (var statement : statements) {
            statement(statement, pending);
        }
    }

    private void statement(BoundStatement statement, boolean pending) {
        switch (statement) {
            case BoundStatement.ExpressionStatement expression -> expression(expression.expression(), pending);
            case BoundStatement.Store store -> expression(store.value(), pending);
            case BoundStatement.ModuleVariableStore _,
                    BoundStatement.GlobalVariableStore _,
                    BoundStatement.JavaFieldStore _ -> storeOutsideLocals(statement, pending);
            case BoundStatement.Lowered lowered -> lowered(lowered, pending);
            case BoundStatement.If ifStatement -> arms(ifStatement.arms(), ifStatement.elseBlock(), pending);
            case BoundStatement.BlockStatement block -> block(block.block(), pending);
            case BoundStatement.Loop loop -> loop(loop, pending);
            case BoundStatement.CollectionLoop loop -> {
                needy(pending, loop);
                block(loop.body(), pending);
            }
            case BoundStatement.Jump jump -> {
                if (jump instanceof BoundStatement.Return returned) {
                    optional(returned.value(), pending);
                }
            }
            case BoundStatement.FieldStore _,
                    BoundStatement.ElementStore _,
                    BoundStatement.Discard _,
                    BoundStatement.MatchStatement _,
                    BoundStatement.While _,
                    BoundStatement.For _,
                    BoundStatement.CollectionFor _,
                    BoundStatement.Wait _ -> violations.add("not lowered: " + statement);
        }
    }

    /// A store in a module or global variable evaluates its value after the variable's cell, except the
    /// initialiser of a module variable, which runs in a method of its own; a store in a Java field after its
    /// receiver, if it has one.
    private void storeOutsideLocals(BoundStatement statement, boolean pending) {
        switch (statement) {
            case BoundStatement.ModuleVariableDeclaration declaration -> expression(declaration.initializer(), false);
            case BoundStatement.ModuleVariableStore store -> expression(store.value(), true);
            case BoundStatement.GlobalVariableStore store -> expression(store.value(), true);
            case BoundStatement.JavaFieldStore store -> operands(Operands.of(store), pending, store.receiver() != null);
            default -> throw new IllegalArgumentException("not a store outside locals: " + statement);
        }
    }

    private void loop(BoundStatement.Loop loop, boolean pending) {
        needy(pending, loop);
        optional(loop.condition(), pending);
        block(loop.body(), pending);
        statements(loop.step(), pending);
    }

    private void lowered(BoundStatement.Lowered lowered, boolean pending) {
        switch (lowered) {
            case BoundStatement.ScalarAssignment assignment -> {
                var firstIsCell = !assignment.targets().isEmpty()
                        && assignment.targets().getFirst() instanceof ScalarPlace.CellPlace;
                operands(assignment.sources(), pending, firstIsCell);
            }
            case BoundStatement.RegisterWrite write -> expression(write.value(), true);
            case BoundStatement.MaterialisedCall call -> expression(call.call(), pending);
            case BoundStatement.Suspend suspend -> optional(suspend.operand(), pending);
            case BoundStatement.ColumnWrite write ->
                operands(List.of(write.storage(), write.index(), write.value()), pending, false);
            case BoundStatement.ExitCleanup _ -> {
                // No expression.
            }
            case BoundStatement.LoweredMatch match -> {
                for (var arm : match.arms()) {
                    optional(arm.guard(), pending);
                    var body = arm.body();
                    if (body != null) {
                        block(body, pending);
                    }
                }
                var otherwise = match.otherwise();
                if (otherwise != null) {
                    block(otherwise, pending);
                }
            }
        }
    }

    private void arms(List<BoundIfArm> arms, @Nullable BoundBlock elseBlock, boolean pending) {
        for (var arm : arms) {
            expression(arm.condition().head(), pending);
            block(arm.block(), pending);
        }
        if (elseBlock != null) {
            block(elseBlock, pending);
        }
    }

    private void optional(@Nullable BoundExpression expression, boolean pending) {
        if (expression != null) {
            expression(expression, pending);
        }
    }

    private void expression(BoundExpression expression, boolean pending) {
        if (NeedyNodes.isNeedyCall(expression)) {
            needy(pending, expression);
        }
        switch (expression) {
            case BoundExpression.BlockValue block -> block(block.block(), pending);
            case BoundExpression.IfValue ifValue -> arms(ifValue.arms(), ifValue.elseBlock(), pending);
            case BoundExpression.SwitchValue switchValue -> {
                expression(switchValue.selector(), pending);
                switchValue.cases().forEach(value -> expression(value, pending));
            }
            case BoundExpression.Binary binary
            when ExpressionCompletion.isShortCircuit(binary) -> {
                // The left operand is consumed by the jump before the right one runs.
                expression(binary.left(), pending);
                expression(binary.right(), pending);
            }
            case BoundExpression.Print print -> expression(print.argument(), true);
            case BoundExpression.JavaNew construction -> operands(construction.arguments(), pending, true);
            case BoundExpression.BuiltinCall call -> operands(call.arguments(), pending, pushesFirst(call));
            case BoundExpression.Invocation invocation -> operands(Operands.of(invocation), pending, false);
            default -> operands(EmissionOperands.of(expression), pending, false);
        }
    }

    /// Walks `operands`, evaluated in order, each but the first on the values of the ones before it, and the first
    /// too when the emitter pushes a constant before it.
    private void operands(List<BoundExpression> operands, boolean pending, boolean pushedFirst) {
        for (var index = 0; index < operands.size(); index++) {
            expression(operands.get(index), pending || pushedFirst || index > 0);
        }
    }

    private void needy(boolean pending, Object node) {
        needyNodes++;
        if (pending) {
            violations.add("a needy node on a stack that may not be empty: " + node);
        }
    }

    /// Returns whether the emitter pushes something before the arguments of `call`: the random generator, the
    /// array of a long interpolation, or the return registers of a helper that returns a compound value.
    private static boolean pushesFirst(BoundExpression.BuiltinCall call) {
        return call.function().compilation() instanceof BuiltinFunction.GeneratorMethod
                || call.function().compilation() instanceof BuiltinFunction.ArrayHelper
                || call.function().compilation() instanceof BuiltinFunction.CompoundHelper;
    }
}
