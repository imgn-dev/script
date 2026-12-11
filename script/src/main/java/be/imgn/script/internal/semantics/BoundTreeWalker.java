package be.imgn.script.internal.semantics;

import java.util.List;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

/// Visits every statement and expression of a bound or lowered tree, for the checks that look at the whole tree: the
/// initialisation order of module variables, and the size of the code before it is generated.
public final class BoundTreeWalker {

    private final Consumer<BoundStatement> onStatement;
    private final Consumer<BoundExpression> onExpression;
    private final Scopes scopes;

    public BoundTreeWalker(Consumer<BoundStatement> onStatement, Consumer<BoundExpression> onExpression) {
        this(onStatement, onExpression, Scopes.NONE);
    }

    /// Creates a walker that also tells `scopes` where it enters and leaves each block, and where it leaves
    /// each statement, after its parts.
    public BoundTreeWalker(
            Consumer<BoundStatement> onStatement, Consumer<BoundExpression> onExpression, Scopes scopes) {
        this.onStatement = onStatement;
        this.onExpression = onExpression;
        this.scopes = scopes;
    }

    public void walk(BoundStatement statement) {
        onStatement.accept(statement);
        switch (statement) {
            case BoundStatement.Discarding discarding -> walk(discarding.value());
            case BoundStatement.Store store -> walk(store.value());
            case BoundStatement.ModuleVariableStore store -> walk(store.value());
            case BoundStatement.GlobalVariableStore store -> walk(store.value());
            case BoundStatement.JavaFieldStore _, BoundStatement.FieldStore _, BoundStatement.ElementStore _ ->
                walkPlaceStore(statement);
            case BoundStatement.Lowered lowered -> walkLowered(lowered);
            case BoundStatement.Branching branching -> walkBranching(branching);
            case BoundStatement.BlockStatement block -> walk(block.block());
            case BoundStatement.Looping looping -> walkLooping(looping);
            case BoundStatement.Jump jump -> walkJump(jump);
        }
        scopes.exitStatement(statement);
    }

    public void walk(BoundExpression expression) {
        onExpression.accept(expression);
        switch (expression) {
            case BoundExpression.Operation operation -> walkOperation(operation);
            case BoundExpression.Invocation invocation -> walkAll(Operands.of(invocation));
            case BoundExpression.JavaFieldRead read -> walkAll(Operands.of(read));
            case BoundExpression.BlockValue block -> walk(block.block());
            case BoundExpression.IfValue ifValue -> walkIf(ifValue.arms(), ifValue.elseBlock());
            case BoundExpression.MatchValue match -> walkMatch(match.scrutinee(), match.arms());
            case BoundExpression.Compound compound -> walkAll(Operands.of(compound));
            case BoundExpression.Lowered lowered -> walkAll(Operands.of(lowered));
            case BoundExpression.CollectionExpression collection -> walkAll(Operands.of(collection));
            // The captured locals are read where the lambda stands; its body is a function body of its own.
            case BoundExpression.Lambda lambda -> walkAll(lambda.captures());
            case BoundExpression.Literal _,
                    BoundExpression.LocalRead _,
                    BoundExpression.ModuleVariableRead _,
                    BoundExpression.GlobalVariableRead _,
                    BoundExpression.HostArrayRead _,
                    BoundExpression.ErrorExpression _ -> {
                // A leaf.
            }
        }
    }

    private void walk(BoundBlock block) {
        scopes.enterBlock();
        for (var statement : block.statements()) {
            walk(statement);
        }
        var value = block.value();
        if (value != null) {
            walk(value);
        }
        scopes.exitBlock();
    }

    /// Walks a statement only lowering creates: its operands, or the guards and blocks of a lowered `match`.
    private void walkLowered(BoundStatement.Lowered lowered) {
        if (!(lowered instanceof BoundStatement.LoweredMatch match)) {
            walkAll(Operands.of(lowered));
            return;
        }
        for (var arm : match.arms()) {
            var guard = arm.guard();
            if (guard != null) {
                walk(guard);
            }
            var body = arm.body();
            if (body != null) {
                walk(body);
            }
        }
        var otherwise = match.otherwise();
        if (otherwise != null) {
            walk(otherwise);
        }
    }

    private void walkOperation(BoundExpression.Operation operation) {
        switch (operation) {
            case BoundExpression.Unary unary -> walk(unary.operand());
            case BoundExpression.Conversion conversion -> walk(conversion.operand());
            case BoundExpression.JavaWidening widening -> walk(widening.operand());
            case BoundExpression.JavaCallback callback -> walk(callback.function());
            case BoundExpression.Interpolation interpolation -> walkAll(interpolation.parts());
            case BoundExpression.Binary binary -> {
                walk(binary.left());
                walk(binary.right());
            }
        }
    }

    private void walkJump(BoundStatement.Jump jump) {
        var value = jump instanceof BoundStatement.Return returnStatement ? returnStatement.value() : null;
        if (value != null) {
            walk(value);
        }
    }

    private void walkIf(List<BoundIfArm> arms, @Nullable BoundBlock elseBlock) {
        for (var arm : arms) {
            walk(arm.condition().head());
            walk(arm.block());
        }
        if (elseBlock != null) {
            walk(elseBlock);
        }
    }

    private void walkBranching(BoundStatement.Branching branching) {
        switch (branching) {
            case BoundStatement.If ifStatement -> walkIf(ifStatement.arms(), ifStatement.elseBlock());
            case BoundStatement.MatchStatement match -> walkMatch(match.scrutinee(), match.arms());
        }
    }

    private void walkMatch(BoundExpression scrutinee, List<BoundArm> arms) {
        walk(scrutinee);
        for (var arm : arms) {
            var guard = arm.guard();
            if (guard != null) {
                walk(guard);
            }
            walk(arm.body());
        }
    }

    private void walkLooping(BoundStatement.Looping looping) {
        switch (looping) {
            case BoundStatement.While whileLoop -> {
                walk(whileLoop.condition());
                walk(whileLoop.body());
            }
            case BoundStatement.For forLoop -> {
                walk(forLoop.start());
                walk(forLoop.end());
                walk(forLoop.body());
            }
            case BoundStatement.Loop loop -> {
                var condition = loop.condition();
                if (condition != null) {
                    walk(condition);
                }
                walk(loop.body());
                for (var step : loop.step()) {
                    walk(step);
                }
            }
            case BoundStatement.CollectionFor forLoop -> {
                walk(forLoop.collection());
                walk(forLoop.body());
            }
            case BoundStatement.CollectionLoop loop -> walk(loop.body());
        }
    }

    private void walkAll(List<BoundExpression> expressions) {
        for (var expression : expressions) {
            walk(expression);
        }
    }

    /// Walks the operands of `store`, a store into a field or an element.
    private void walkPlaceStore(BoundStatement store) {
        switch (store) {
            case BoundStatement.JavaFieldStore javaStore -> walkAll(Operands.of(javaStore));
            case BoundStatement.FieldStore fieldStore -> walk(fieldStore.value());
            case BoundStatement.ElementStore elementStore ->
                walkAll(Operands.placeOperands(elementStore.place(), List.of(elementStore.value())));
            default -> throw new IllegalArgumentException("not a store into a place: " + store);
        }
    }

    /// Follows the scopes of a walk, for the checks that need to know where blocks and statements end.
    public interface Scopes {

        /// Follows nothing.
        Scopes NONE = new Scopes() {};

        /// Called before the statements of a block.
        default void enterBlock() {}

        /// Called after the statements and the value of a block.
        default void exitBlock() {}

        /// Called after the parts of `statement`, which the walk reached before them.
        default void exitStatement(BoundStatement statement) {}
    }
}
