package be.imgn.script.internal.codegen;

import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.BoundTreeWalker;
import be.imgn.script.internal.semantics.LocalVariable;
import be.imgn.script.internal.semantics.Operands;
import java.util.IdentityHashMap;
import java.util.List;

/// The depth units of the interpreted frame of a method of a metered compile (milestone 8 design CD2):
/// `ceil((8 × (L + S) + 160) / 128)`, `L` and `S` its local slots and its operand stack, estimated generously from
/// its lowered code. `L` counts every local it declares as if none were ever free again ([ModuleSizeCheck]), the
/// pool of its counted locals and a few temporaries; `S` counts, for the deepest expression or lowered statement,
/// two slots per operand evaluated before it at each level, and a margin per level for what the emitter pushes
/// besides (the meter, a storage, a column). The metering audit checks the estimate against the `max_locals +
/// max_stack` of every method the suite compiles.
final class FrameSizeEstimate {

    /// The bytes of a unit of depth.
    static final int UNIT_BYTES = 128;

    /// The bytes of an interpreted frame besides its slots.
    private static final int FRAME_BYTES = 160;

    /// The bytes of a local or a stack slot.
    private static final int SLOT_BYTES = 8;

    /// The stack slots of an operand: a `long` or `double` takes two, so every operand counts two.
    private static final int OPERAND_SLOTS = 2;

    /// What the emitter pushes at each level besides the operands.
    private static final int LEVEL_SLOTS = 4;

    /// The locals the emitter reserves besides the declared ones: the operands it spills, a return's value.
    private static final int TEMPORARY_SLOTS = 8;

    /// The stack slots of each expression visited, by identity.
    private final IdentityHashMap<BoundExpression, Integer> stacks = new IdentityHashMap<>();

    private int deepest;

    private FrameSizeEstimate() {}

    /// Returns the depth units of the frame of a metered method with `parameters` and the code `code`.
    static int units(List<LocalVariable> parameters, List<BoundStatement> code) {
        var estimate = new FrameSizeEstimate();
        long slots = TEMPORARY_SLOTS;
        for (var parameter : parameters) {
            slots += JvmTypes.typeKindOf(parameter.type()).slotSize();
        }
        for (var statement : code) {
            new BoundTreeWalker(estimate::visit, estimate::visit).walk(statement);
            slots += ModuleSizeCheck.localSlots(List.of(), statement, true)
                    + CleanupHandlerEmitter.countedLocalsOf(statement).size();
        }
        slots += estimate.deepest;
        return unitsOf(slots);
    }

    /// Returns the depth units of an interpreted frame of `slots` local and stack slots.
    static int unitsOf(long slots) {
        return (int) Math.min(MeteringPlan.SATURATION, Math.ceilDiv(SLOT_BYTES * slots + FRAME_BYTES, UNIT_BYTES));
    }

    private void visit(BoundStatement statement) {
        if (statement instanceof BoundStatement.Lowered lowered) {
            deepest = Math.max(deepest, operands(Operands.of(lowered)));
        }
    }

    private void visit(BoundExpression expression) {
        deepest = Math.max(deepest, stackOf(expression));
    }

    /// Returns the stack slots `expression` takes at most while it is evaluated, on an empty stack. A block, an
    /// `if` or a `match` that yields a value counts its value only: the statements in it start on a stack the
    /// emitter spilled, and the walk visits their expressions on their own.
    private int stackOf(BoundExpression expression) {
        var known = stacks.get(expression);
        if (known != null) {
            return known;
        }
        var slots = switch (expression) {
            case BoundExpression.Operation operation -> stackOfOperation(operation);
            case BoundExpression.Invocation invocation -> operands(Operands.of(invocation));
            case BoundExpression.JavaFieldRead read -> operands(Operands.of(read));
            case BoundExpression.Compound compound -> operands(Operands.of(compound));
            case BoundExpression.Lowered lowered -> operands(Operands.of(lowered));
            case BoundExpression.CollectionExpression collection -> operands(Operands.of(collection));
            case BoundExpression.Lambda lambda -> operands(lambda.captures());
            case BoundExpression.BlockValue _, BoundExpression.IfValue _, BoundExpression.MatchValue _ ->
                OPERAND_SLOTS + LEVEL_SLOTS;
            case BoundExpression.Leaf _ -> OPERAND_SLOTS;
        };
        stacks.put(expression, slots);
        return slots;
    }

    /// Returns the stack slots `operation` takes at most while it is evaluated, on an empty stack.
    private int stackOfOperation(BoundExpression.Operation operation) {
        return switch (operation) {
            case BoundExpression.Unary unary -> stackOf(unary.operand()) + LEVEL_SLOTS;
            case BoundExpression.Conversion conversion -> stackOf(conversion.operand()) + LEVEL_SLOTS;
            case BoundExpression.JavaWidening widening -> stackOf(widening.operand()) + LEVEL_SLOTS;
            case BoundExpression.JavaCallback callback -> stackOf(callback.function()) + LEVEL_SLOTS;
            case BoundExpression.Interpolation interpolation -> operands(interpolation.parts());
            case BoundExpression.Binary binary -> operands(List.of(binary.left(), binary.right()));
        };
    }

    /// Returns the stack slots of evaluating `operands` in order, each on the values of those before it.
    private int operands(List<BoundExpression> operands) {
        var slots = OPERAND_SLOTS * operands.size();
        for (var index = 0; index < operands.size(); index++) {
            slots = Math.max(slots, OPERAND_SLOTS * index + stackOf(operands.get(index)));
        }
        return slots + LEVEL_SLOTS;
    }
}
