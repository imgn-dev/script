package be.imgn.script.internal.lowering;

import be.imgn.script.internal.semantics.BoundBinaryOperator;
import be.imgn.script.internal.semantics.BoundBlock;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundIfArm;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.BoundUnaryOperator;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.ExpressionCompletion;
import be.imgn.script.internal.semantics.LocalVariable;
import be.imgn.script.internal.semantics.LocalVariable.LocalKind;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.syntax.SourceSpan;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// The last pass of lowering (milestone 4 design 7.5, rule 8): it rewrites a lowered tree so that every needy node
/// ([NeedyNodes]) runs on an empty operand stack. What would be pending under a needy node is evaluated first, into
/// hidden `let`s, and the statements of value blocks holding needy nodes move out to the statement list they are
/// evaluated in.
///
/// The rewritten statements are placed by **evaluation point**, the statement list that runs once each time an
/// expression is evaluated, so that each runs exactly when, and as often as, the expression it comes from: the
/// statements of a block; a later condition of an `if` (the chain is split before it, its arms becoming the `else`
/// block of the arm before it); the right operand of `&&` and `||` (rewritten as an `if` when it holds a needy
/// node); the block of each branch and arm; a guard (which becomes a guard block, `{ P; r }`, at its leaf); and the
/// condition of a loop (which becomes the loop's first statements, followed by `if !r { break; }`).
///
/// [#spill] works on an expression and a flag, `top`, that says whether the expression itself sits on an empty stack:
/// the whole value of an expression statement, of a `let`, of a `return`, of a plain assignment to a local or of a
/// store in a static Java field, a module variable's initialiser (evaluated in a method of its own), a condition, or
/// the value of a block. An assignment to a module or global variable has the variable's cell, and a store in an
/// instance field its receiver, under its value; `print`, `new` and calls of the random generator push constants
/// before their operands ([EmissionOperands]): operands are never `top`.
///
/// Spilling keeps the invariant [Completion] states: what it moves completes normally, since lowering has already
/// turned an operand that cannot complete into a statement. A spilled `let` has the span of the expression it holds,
/// so a trap still reports its line. Nodes without a needy node are returned unchanged. Like the rest of lowering,
/// it uses plain loops rather than streams in the recursion (see [Lowerer]), and an `if` chain is split without
/// recursion.
final class Spiller {

    /// The name of the hidden locals that hold spilled values.
    static final String SPILLED = "spilled";

    private Spiller() {}

    /// Returns `block` with its statements rewritten and its value, which sits on an empty stack, spilled.
    static BoundBlock lowerBlock(BoundBlock block) {
        var statements = new ArrayList<>(lowerStatements(block.statements()));
        var value = block.value();
        if (value != null && NeedyNodes.contains(value)) {
            var spilled = spill(value, true);
            statements.addAll(spilled.statements());
            value = spilled.residual();
        }
        return new BoundBlock(statements, value, block.completesNormally(), block.span());
    }

    /// Returns the statements that `statements` become, in order.
    static List<BoundStatement> lowerStatements(List<BoundStatement> statements) {
        var lowered = new ArrayList<BoundStatement>();
        for (var index = 0; index < statements.size(); index++) {
            var statement = statements.get(index);
            if (NeedyNodes.contains(statement)) {
                var parts = lower(statement);
                lowered.addAll(index == statements.size() - 1 ? parts : StatementScopes.scoped(statement, parts));
            } else {
                lowered.add(statement);
            }
        }
        return lowered;
    }

    /// Returns the statements that `statement`, which holds a needy node, becomes.
    private static List<BoundStatement> lower(BoundStatement statement) {
        return switch (statement) {
            case BoundStatement.ExpressionStatement expressionStatement ->
                lowerValueStatement(expressionStatement, expressionStatement.expression(), true);
            case BoundStatement.Store store -> lowerValueStatement(store, store.value(), true);
            case BoundStatement.ModuleVariableStore store -> lowerModuleVariableStore(store);
            case BoundStatement.GlobalVariableStore store -> lowerValueStatement(store, store.value(), false);
            case BoundStatement.JavaFieldStore store -> lowerJavaFieldStore(store);
            case BoundStatement.Lowered lowered -> lowerLowered(lowered);
            case BoundStatement.Branching branching -> lowerBranching(branching);
            case BoundStatement.BlockStatement block ->
                List.of(new BoundStatement.BlockStatement(lowerBlock(block.block())));
            case BoundStatement.Looping looping -> List.of(lowerLoop(looping));
            case BoundStatement.Jump jump -> lowerJump(jump);
            case BoundStatement.FieldStore _,
                    BoundStatement.Discard _,
                    BoundStatement.ElementStore _,
                    BoundStatement.Wait _ -> throw notLowered(statement);
        };
    }

    /// Returns the statements a statement made of one `value` becomes: the statements spilled from the value, then
    /// the statement with the residual value, unless the spilled statements cannot complete normally.
    private static List<BoundStatement> lowerValueStatement(
            BoundStatement statement, BoundExpression value, boolean top) {
        var spilled = spill(value, top);
        var statements = new ArrayList<>(spilled.statements());
        var residual = spilled.residual();
        var isEmpty = statement instanceof BoundStatement.ExpressionStatement && isNothing(residual);
        if (Completion.endsNormally(statements) && !isEmpty) {
            statements.add(withValue(statement, residual));
        }
        return statements;
    }

    /// The declaration of a module variable evaluates its initialiser in a method of its own (`$init$name`), on an
    /// empty stack, so what it spills stays in the initialiser, as a value block. An assignment evaluates its value
    /// after the variable's cell.
    private static List<BoundStatement> lowerModuleVariableStore(BoundStatement.ModuleVariableStore store) {
        if (store instanceof BoundStatement.ModuleVariableDeclaration declaration) {
            var initializer = valueBlock(declaration.initializer());
            return List.of(
                    new BoundStatement.ModuleVariableDeclaration(declaration.variable(), initializer, store.span()));
        }
        return lowerValueStatement(store, store.value(), false);
    }

    /// Returns `statement`, a statement made of one value, with `value` in its place.
    private static BoundStatement withValue(BoundStatement statement, BoundExpression value) {
        var span = statement.span();
        return switch (statement) {
            case BoundStatement.ExpressionStatement _ -> new BoundStatement.ExpressionStatement(value, span);
            case BoundStatement.VariableDeclaration declaration ->
                new BoundStatement.VariableDeclaration(declaration.variable(), value, span);
            case BoundStatement.Assignment assignment ->
                new BoundStatement.Assignment(assignment.variable(), value, span);
            case BoundStatement.ModuleVariableAssignment assignment ->
                new BoundStatement.ModuleVariableAssignment(assignment.variable(), value, span);
            case BoundStatement.GlobalVariableAssignment assignment ->
                new BoundStatement.GlobalVariableAssignment(assignment.path(), assignment.signature(), value, span);
            case BoundStatement.JavaFieldAssignment assignment ->
                new BoundStatement.JavaFieldAssignment(assignment.field(), null, value, span);
            case BoundStatement.Return _ -> new BoundStatement.Return(value, span);
            default -> throw notLowered(statement);
        };
    }

    /// A store in an instance field evaluates its receiver, then its value; one in a static field only its value,
    /// on an empty stack.
    private static List<BoundStatement> lowerJavaFieldStore(BoundStatement.JavaFieldStore store) {
        if (!(store instanceof BoundStatement.JavaFieldAssignment assignment)) {
            throw notLowered(store);
        }
        var receiver = assignment.receiver();
        if (receiver == null) {
            return lowerValueStatement(assignment, assignment.value(), true);
        }
        var spilled = spillOperands(List.of(receiver, assignment.value()));
        var statements = new ArrayList<>(spilled.statements());
        if (Completion.endsNormally(statements)) {
            var operands = spilled.operands();
            statements.add(new BoundStatement.JavaFieldAssignment(
                    assignment.field(), operands.getFirst(), operands.get(1), assignment.span()));
        }
        return statements;
    }

    /// A scalar assignment evaluates its sources in order, each after the cell it goes to, if any: they are
    /// operands. A register write writes a local or a constant, which holds no needy node.
    private static List<BoundStatement> lowerLowered(BoundStatement.Lowered lowered) {
        return switch (lowered) {
            case BoundStatement.ScalarAssignment assignment -> {
                var spilled = spillOperands(assignment.sources());
                var statements = new ArrayList<>(spilled.statements());
                if (Completion.endsNormally(statements)) {
                    statements.add(new BoundStatement.ScalarAssignment(
                            assignment.targets(), spilled.operands(), assignment.span()));
                }
                yield statements;
            }
            case BoundStatement.RegisterWrite write -> List.of(write);
            case BoundStatement.ExitCleanup cleanup -> List.of(cleanup);
            case BoundStatement.ColumnWrite write -> {
                var spilled = spillOperands(List.of(write.storage(), write.index(), write.value()));
                var statements = new ArrayList<>(spilled.statements());
                if (Completion.endsNormally(statements)) {
                    var operands = spilled.operands();
                    statements.add(new BoundStatement.ColumnWrite(
                            operands.getFirst(), write.column(), operands.get(1), operands.get(2), write.span()));
                }
                yield statements;
            }
            case BoundStatement.LoweredMatch match -> List.of(lowerMatch(match));
            case BoundStatement.MaterialisedCall call -> lowerMaterialisedCall(call);
            case BoundStatement.Suspend suspend -> lowerSuspend(suspend);
        };
    }

    /// A suspension computes its seconds, if it has any, on an empty stack; what they spill comes first, local to
    /// the statement, so never part of a live set.
    private static List<BoundStatement> lowerSuspend(BoundStatement.Suspend suspend) {
        var operand = suspend.operand();
        if (operand == null) {
            return List.of(suspend);
        }
        var spilled = spill(operand, true);
        var statements = new ArrayList<>(spilled.statements());
        if (Completion.endsNormally(statements)) {
            statements.add(new BoundStatement.Suspend(
                    suspend.state(),
                    suspend.liveSet(),
                    suspend.form(),
                    spilled.residual(),
                    suspend.checksPins(),
                    suspend.span()));
        }
        return Collections.unmodifiableList(statements);
    }

    /// A materialised call is a statement, so the call itself runs on an empty stack; what its operands spill comes
    /// first.
    private static List<BoundStatement> lowerMaterialisedCall(BoundStatement.MaterialisedCall call) {
        var spilled = spill(call.call(), true);
        var statements = new ArrayList<>(spilled.statements());
        if (Completion.endsNormally(statements)) {
            statements.add(new BoundStatement.MaterialisedCall(
                    spilled.residual(), call.targets(), call.errorRead(), call.span()));
        }
        return statements;
    }

    /// A lowered `match` has its scrutinee in locals already: its guards and its blocks are evaluation points of
    /// their own, each starting with an empty stack.
    private static BoundStatement lowerMatch(BoundStatement.LoweredMatch match) {
        var arms = new ArrayList<BoundStatement.LoweredMatch.MatchArm>();
        for (var arm : match.arms()) {
            var guard = arm.guard();
            var body = arm.body();
            arms.add(new BoundStatement.LoweredMatch.MatchArm(
                    arm.bindings(), guard == null ? null : valueBlock(guard), body == null ? null : lowerBlock(body)));
        }
        var otherwise = match.otherwise();
        return new BoundStatement.LoweredMatch(
                match.scrutineeType(),
                match.scrutinee(),
                match.tree(),
                arms,
                otherwise == null ? null : lowerBlock(otherwise),
                match.completesNormally(),
                match.span());
    }

    /// Returns `value`, which is evaluated on an empty stack, as a value block `{ P; r }` of what it spills and its
    /// residual; `value` itself when it spills nothing. A guard becomes such a guard block, which stays at its
    /// leaf.
    private static BoundExpression valueBlock(BoundExpression value) {
        var spilled = spill(value, true);
        if (spilled.statements().isEmpty()) {
            return spilled.residual();
        }
        var block = new BoundBlock(spilled.statements(), spilled.residual(), true, value.span());
        return new BoundExpression.BlockValue(block, value.type());
    }

    private static List<BoundStatement> lowerBranching(BoundStatement.Branching branching) {
        if (!(branching instanceof BoundStatement.If ifStatement)) {
            throw notLowered(branching);
        }
        var chain = lowerChain(ifStatement.arms(), ifStatement.elseBlock(), null, ifStatement.span());
        var statements = new ArrayList<>(chain.before());
        statements.add(new BoundStatement.If(
                chain.arms(), chain.elseBlock(), ifStatement.completesNormally(), ifStatement.span()));
        return statements;
    }

    /// A loop's body and step are statement lists of their own. A condition holding a needy node is evaluated
    /// before every iteration, so its spilled statements become the first statements of a loop without
    /// condition, followed by `if !condition { break; }`: `continue` runs the step and comes back to them. A
    /// collection loop has no condition to spill.
    private static BoundStatement lowerLoop(BoundStatement.Looping looping) {
        if (looping instanceof BoundStatement.CollectionLoop loop) {
            var body = lowerBlock(loop.body());
            return new BoundStatement.CollectionLoop(loop.target(), loop.storage(), loop.index(), body, loop.span());
        }
        if (!(looping instanceof BoundStatement.Loop loop)) {
            throw notLowered(looping);
        }
        var body = lowerBlock(loop.body());
        var step = lowerStatements(loop.step());
        var condition = loop.condition();
        if (condition == null || !NeedyNodes.contains(condition)) {
            return new BoundStatement.Loop(
                    loop.target(), condition, body, step, loop.range(), loop.completesNormally(), loop.span());
        }
        var spilled = spill(condition, true);
        var statements = new ArrayList<>(spilled.statements());
        statements.add(breakUnless(spilled.residual(), loop));
        statements.addAll(body.statements());
        var testedBody = new BoundBlock(statements, body.value(), body.completesNormally(), body.span());
        return new BoundStatement.Loop(
                loop.target(), null, testedBody, step, loop.range(), loop.completesNormally(), loop.span());
    }

    /// Returns `if !condition { break; }`, leaving `loop`, with the span of the condition.
    private static BoundStatement breakUnless(BoundExpression condition, BoundStatement.Loop loop) {
        var span = condition.span();
        var negated = new BoundExpression.Unary(BoundUnaryOperator.BOOL_NOT, condition, BuiltinType.BOOL, span, span);
        var leave = new BoundBlock(List.of(new BoundStatement.Break(loop.target(), span)), null, false, span);
        return new BoundStatement.If(List.of(new BoundIfArm(negated, leave)), null, true, span);
    }

    private static List<BoundStatement> lowerJump(BoundStatement.Jump jump) {
        if (jump instanceof BoundStatement.Return(var value, var _) && value != null) {
            return lowerValueStatement(jump, value, true);
        }
        return List.of(jump);
    }

    /// Returns the statements to run before `expression` and the residual expression to evaluate after them, which
    /// together evaluate `expression`; `top` says whether `expression` sits on an empty stack.
    static Spilled spill(BoundExpression expression, boolean top) {
        if (!NeedyNodes.contains(expression)) {
            return new Spilled(List.of(), expression);
        }
        return switch (expression) {
            case BoundExpression.BlockValue block -> spillBlockValue(block, top);
            case BoundExpression.IfValue ifValue -> spillIfValue(ifValue, top);
            case BoundExpression.Binary binary
            when ExpressionCompletion.isShortCircuit(binary) && NeedyNodes.contains(binary.right()) ->
                spillIfValue(asIf(binary), top);
            default -> spillOperation(expression, top);
        };
    }

    /// A value block's statements move to the evaluation point it sits in, followed by what its value spills.
    private static Spilled spillBlockValue(BoundExpression.BlockValue block, boolean top) {
        var statements = new ArrayList<>(lowerStatements(block.block().statements()));
        var value = block.block().value();
        if (value == null) {
            return new Spilled(statements, nothing(block.type(), block.span()));
        }
        var spilled = spill(value, top);
        statements.addAll(spilled.statements());
        return new Spilled(statements, spilled.residual());
    }

    /// An `if` used as a value runs its first condition where it stands; it is then held in a hidden local, unless
    /// it sits on an empty stack, so that what it holds runs on one.
    private static Spilled spillIfValue(BoundExpression.IfValue ifValue, boolean top) {
        var span = ifValue.span();
        var chain = lowerChain(ifValue.arms(), ifValue.elseBlock(), ifValue.type(), span);
        var elseBlock = chain.elseBlock();
        if (elseBlock == null) {
            throw new IllegalStateException("an 'if' value without an 'else' block: " + ifValue);
        }
        var lowered = new BoundExpression.IfValue(chain.arms(), elseBlock, ifValue.type(), span);
        if (top) {
            return new Spilled(chain.before(), lowered);
        }
        var statements = new ArrayList<>(chain.before());
        return new Spilled(statements, hold(lowered, statements));
    }

    /// Returns `a && b` as `if a { b } else { false }`, and `a || b` as `if a { true } else { b }`, whose branch
    /// is an evaluation point of its own.
    private static BoundExpression.IfValue asIf(BoundExpression.Binary binary) {
        var span = binary.span();
        var isAnd = binary.operator() == BoundBinaryOperator.BOOL_AND;
        var right =
                new BoundBlock(List.of(), binary.right(), true, binary.right().span());
        var decided = new BoundBlock(List.of(), new BoundExpression.BooleanLiteral(!isAnd, span), true, span);
        var arm = new BoundIfArm(binary.left(), isAnd ? right : decided);
        return new BoundExpression.IfValue(List.of(arm), isAnd ? decided : right, BuiltinType.BOOL, span);
    }

    /// Any other operation: its operands are spilled in emission order; a needy call that does not sit on an empty
    /// stack is then held in a hidden local.
    private static Spilled spillOperation(BoundExpression expression, boolean top) {
        var spilled = spillOperands(EmissionOperands.of(expression));
        var residual = EmissionOperands.with(expression, spilled.operands());
        var statements = new ArrayList<>(spilled.statements());
        if (!top && NeedyNodes.isNeedyCall(expression) && Completion.endsNormally(statements)) {
            residual = hold(residual, statements);
        }
        return new Spilled(statements, residual);
    }

    /// Spills `operands`, in emission order, up to the last that holds a needy node: each one's statements, then,
    /// unless it is that last one or pure, its value into a hidden local, since what the later ones spill may
    /// change it, and it would be pending under them. The operands after the last are left as they are.
    private static SpilledOperands spillOperands(List<BoundExpression> operands) {
        var last = -1;
        for (var index = 0; index < operands.size(); index++) {
            if (NeedyNodes.contains(operands.get(index))) {
                last = index;
            }
        }
        var statements = new ArrayList<BoundStatement>();
        var residuals = new ArrayList<>(operands);
        for (var index = 0; index <= last && Completion.endsNormally(statements); index++) {
            var spilled = spill(operands.get(index), false);
            statements.addAll(spilled.statements());
            var residual = spilled.residual();
            if (index < last && !Purity.isPure(residual)) {
                residual = hold(residual, statements);
            }
            residuals.set(index, residual);
        }
        return new SpilledOperands(statements, residuals);
    }

    /// Lowers an `if` chain, used as a statement or, when `valueType` is not `null`, as a value of that type. The
    /// first condition sits where the `if` does, so what it spills comes before the `if`. A later condition sits
    /// on an empty stack, as the earlier conditions were consumed by their jumps; when it spills statements, the
    /// chain is split before it: its arm and the arms after it become the `else` block `{ P; if r { ... } ... }` of
    /// the arm before it. The chain is walked from its end, so that each split wraps what follows it, without
    /// recursion.
    private static Chain lowerChain(
            List<BoundIfArm> arms, @Nullable BoundBlock elseBlock, @Nullable Type valueType, SourceSpan span) {
        var tailArms = new ArrayList<BoundIfArm>();
        var tailElse = elseBlock == null ? null : lowerBlock(elseBlock);
        for (var index = arms.size() - 1; index > 0; index--) {
            var arm = arms.get(index);
            var condition = spill(arm.condition().head(), true);
            tailArms.addFirst(new BoundIfArm(arm.condition().withHead(condition.residual()), lowerBlock(arm.block())));
            if (!condition.statements().isEmpty()) {
                tailElse = splitElse(condition.statements(), tailArms, tailElse, valueType, span);
                tailArms.clear();
            }
        }
        var first = arms.getFirst();
        var condition = spill(first.condition().head(), true);
        tailArms.addFirst(new BoundIfArm(first.condition().withHead(condition.residual()), lowerBlock(first.block())));
        return new Chain(condition.statements(), tailArms, tailElse);
    }

    /// Returns the `else` block `{ statements; if ... }` of a split chain, whose `if` has `arms` and `elseBlock`: a
    /// statement, or the block's value when the chain is a value of type `valueType` that can complete normally.
    private static BoundBlock splitElse(
            List<BoundStatement> statements,
            List<BoundIfArm> arms,
            @Nullable BoundBlock elseBlock,
            @Nullable Type valueType,
            SourceSpan span) {
        var blockStatements = new ArrayList<>(statements);
        if (valueType != null && elseBlock != null) {
            var ifValue = new BoundExpression.IfValue(arms, elseBlock, valueType, span);
            if (Completion.completes(ifValue)) {
                return new BoundBlock(blockStatements, ifValue, true, span);
            }
            blockStatements.add(Completion.asStatement(ifValue, span));
            return new BoundBlock(blockStatements, null, false, span);
        }
        var completes = ExpressionCompletion.ifCompletesNormally(arms, elseBlock);
        blockStatements.add(new BoundStatement.If(arms, elseBlock, completes, span));
        return new BoundBlock(blockStatements, null, completes, span);
    }

    /// Appends to `statements` the declaration of a hidden local holding `value`, and returns its read. A value of
    /// type `()` pushes nothing: it becomes a statement, and its read a block that does nothing.
    private static BoundExpression hold(BoundExpression value, List<BoundStatement> statements) {
        var span = value.span();
        if (value.type() == BuiltinType.UNIT) {
            statements.add(Completion.asStatement(value, span));
            return nothing(value.type(), span);
        }
        var local = new LocalVariable(SPILLED, value.type(), LocalKind.HIDDEN, span);
        statements.add(new BoundStatement.VariableDeclaration(local, value, span));
        return new BoundExpression.LocalRead(local, span);
    }

    /// Returns a value block of type `type` without statements nor value, which does nothing: the residual of a
    /// value block without value.
    private static BoundExpression nothing(Type type, SourceSpan span) {
        return new BoundExpression.BlockValue(new BoundBlock(List.of(), null, true, span), type);
    }

    private static boolean isNothing(BoundExpression expression) {
        return expression instanceof BoundExpression.BlockValue(var block, var _)
                && block.statements().isEmpty()
                && block.value() == null;
    }

    private static IllegalStateException notLowered(BoundStatement statement) {
        return new IllegalStateException("not lowered: " + statement);
    }

    /// The statements spilled from an expression, which run first, and the residual expression evaluated after them.
    record Spilled(List<BoundStatement> statements, BoundExpression residual) {

        Spilled {
            statements = List.copyOf(statements);
        }
    }

    /// The statements spilled from operands, and the residual operands, one per operand and in the same order.
    private record SpilledOperands(List<BoundStatement> statements, List<BoundExpression> operands) {

        SpilledOperands {
            statements = List.copyOf(statements);
            operands = List.copyOf(operands);
        }
    }

    /// A lowered `if` chain: the statements its first condition spills, which run before it, then its arms and its
    /// `else` block, if any.
    private record Chain(
            List<BoundStatement> before,
            List<BoundIfArm> arms,
            @Nullable BoundBlock elseBlock) {

        Chain {
            before = List.copyOf(before);
            arms = List.copyOf(arms);
        }
    }
}
