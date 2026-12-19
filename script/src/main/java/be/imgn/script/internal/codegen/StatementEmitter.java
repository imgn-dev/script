package be.imgn.script.internal.codegen;

import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.runtime.CompilerRuntime;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.ScalarPlace;
import be.imgn.script.internal.semantics.Type;
import java.lang.classfile.TypeKind;
import java.lang.classfile.instruction.CharacterRange;
import java.util.List;
import java.util.Objects;

/// Emits statements. Each statement starts a new line-number entry, so stack traces and debuggers see script lines.
///
/// Statements reach this emitter lowered: a `while` or a compound assignment here is a bug in the lowering stage.
final class StatementEmitter {

    private final EmissionContext context;
    private final ExpressionEmitter expressions;
    private final ControlFlowEmitter controlFlow;
    private final MatchEmitter matches;
    private final CollectionLoopEmitter collectionLoops;

    StatementEmitter(EmissionContext context) {
        this.context = context;
        this.expressions = new ExpressionEmitter(context, this);
        this.controlFlow = new ControlFlowEmitter(context, this, expressions);
        this.matches = new MatchEmitter(context, expressions, controlFlow);
        this.collectionLoops = new CollectionLoopEmitter(context, controlFlow);
    }

    ExpressionEmitter expressions() {
        return expressions;
    }

    ControlFlowEmitter controlFlow() {
        return controlFlow;
    }

    /// Emits `statements`, a block's, in order; in a metered compile, the writes of one store of a compound value
    /// into an element as one ([CollectionEmitter#emitWholeElementStore(List)]), so that a `vm size exceeded` trap
    /// leaves the element as it was (milestone 8 design 9).
    void emitAll(List<BoundStatement> statements) {
        var collections = expressions.collections();
        var index = 0;
        while (index < statements.size()) {
            var writes = collections.wholeElementStore(statements, index);
            if (writes.isEmpty()) {
                emit(statements.get(index));
                index++;
            } else {
                var start = context.startPosition();
                context.markLine(writes.getFirst().span());
                collections.emitWholeElementStore(writes);
                context.endPosition(start, writes.getFirst().span(), CharacterRange.FLAG_STATEMENT);
                index += writes.size();
            }
        }
    }

    /// Emits `statement`, recorded as a position of the method's code ([EmissionContext#endPosition]), except a
    /// block, whose statements are, and a cleanup at a block's exit, which may emit nothing: a trap of the
    /// statement's code that no expression inside it holds, such as a metered loop's charge at its head, reports
    /// the statement's span.
    void emit(BoundStatement statement) {
        if (statement instanceof BoundStatement.BlockStatement || statement instanceof BoundStatement.ExitCleanup) {
            emitCode(statement);
            return;
        }
        var start = context.startPosition();
        emitCode(statement);
        context.endPosition(start, statement.span(), CharacterRange.FLAG_STATEMENT);
    }

    private void emitCode(BoundStatement statement) {
        context.markLine(statement.span());
        switch (statement) {
            case BoundStatement.ExpressionStatement expressionStatement -> {
                expressions.emit(expressionStatement.expression());
                discardValue(expressionStatement.expression().type());
            }
            case BoundStatement.Store store -> emitStore(store);
            case BoundStatement.ModuleVariableStore store ->
                expressions.variables().emitStore(store);
            case BoundStatement.GlobalVariableStore store ->
                expressions.variables().emitStore(store);
            case BoundStatement.JavaFieldStore store -> expressions.java().emitFieldStore(store);
            case BoundStatement.FieldStore _,
                    BoundStatement.Discard _,
                    BoundStatement.ElementStore _,
                    BoundStatement.Wait _ -> throw notLowered(statement);
            case BoundStatement.Lowered lowered -> emitLowered(lowered);
            case BoundStatement.Branching branching -> emitBranching(branching);
            case BoundStatement.BlockStatement block -> controlFlow.emitBlock(block.block());
            case BoundStatement.Looping looping -> emitLooping(looping);
            case BoundStatement.Jump jump -> controlFlow.emitJump(jump);
        }
    }

    /// Pops the unused value of an expression statement of type `type`: two slots for a Java `long` or `double`
    /// (milestone 3 design 4.5), none for unit. The only compound value left in an expression statement after
    /// lowering is the call of a function returning a value without scalars, whose method returns nothing.
    private void discardValue(Type type) {
        if (Layouts.isCompound(type)) {
            return;
        }
        var typeKind = JvmTypes.typeKindOf(type);
        if (typeKind.slotSize() == 2) {
            context.code().pop2();
        } else if (typeKind != TypeKind.VOID) {
            context.code().pop();
        }
    }

    private void emitStore(BoundStatement.Store store) {
        var slots = context.slots();
        var typeKind = JvmTypes.typeKindOf(store.variable().type());
        switch (store) {
            case BoundStatement.VariableDeclaration declaration -> {
                expressions.emit(declaration.initializer());
                context.code().storeLocal(typeKind, slots.declare(declaration.variable()));
                slots.startScope(declaration.variable());
            }
            case BoundStatement.Assignment assignment -> {
                expressions.emit(assignment.value());
                context.code().storeLocal(typeKind, slots.slotOf(assignment.variable()));
            }
            case BoundStatement.CompoundAssignment compound -> throw notLowered(compound);
        }
    }

    private void emitLowered(BoundStatement.Lowered lowered) {
        switch (lowered) {
            case BoundStatement.ScalarAssignment assignment -> emitScalarAssignment(assignment);
            case BoundStatement.RegisterWrite write -> {
                // A metered method gives back its depth before the first register write of the value it returns.
                context.leaveMeter();
                expressions.registers().emitWrite(write);
            }
            case BoundStatement.LoweredMatch match -> matches.emit(match);
            case BoundStatement.MaterialisedCall call -> expressions.java().emitMaterialised(call);
            case BoundStatement.ColumnWrite write -> expressions.collections().emitColumnWrite(write);
            case BoundStatement.ExitCleanup cleanup -> expressions.collections().emitExitCleanup(cleanup);
            case BoundStatement.Suspend suspend ->
                Objects.requireNonNull(context.resumeMethod(), "a suspension outside a coroutine")
                        .emitSuspend(suspend, expressions);
        }
    }

    /// Emits the assignment of a whole compound value (milestone 4 design 7.5, rule 4): every source is pushed, left
    /// to right, each after the cell it goes to when its target is a module or global variable's, then each is
    /// stored into its target, last first, so that no source reads a target already written.
    private void emitScalarAssignment(BoundStatement.ScalarAssignment assignment) {
        if (accountedTargets(assignment) > 1) {
            emitWholeScalarAssignment(assignment);
            return;
        }
        var targets = assignment.targets();
        var sources = assignment.sources();
        for (var index = 0; index < targets.size(); index++) {
            switch (targets.get(index)) {
                case ScalarPlace.CellPlace(var variable) ->
                    expressions.variables().loadCell(variable);
                case ScalarPlace.GlobalCellPlace(var scalar) ->
                    expressions.variables().loadScalarCell(scalar);
                case ScalarPlace.LocalPlace _ -> {
                    // A local takes its value from the stack alone.
                }
            }
            expressions.emit(sources.get(index));
        }
        // Stack: each source, after its cell if it has one, the last on top.
        for (var index = targets.size() - 1; index >= 0; index--) {
            switch (targets.get(index)) {
                case ScalarPlace.LocalPlace(var variable) ->
                    context.code()
                            .storeLocal(
                                    JvmTypes.typeKindOf(variable.type()),
                                    context.slots().slotOf(variable));
                case ScalarPlace.CellPlace(var variable) ->
                    expressions.variables().storeInLoadedCell(variable);
                case ScalarPlace.GlobalCellPlace(var scalar) ->
                    expressions.variables().storeInLoadedScalarCell(scalar);
            }
        }
    }

    /// Emits, in a metered compile, the assignment of a compound value two or more of whose scalars go to cells
    /// whose value may count in the size (milestone 8 design 9): every source evaluated into a local of its own,
    /// left to right, then the change of the VM's size the store makes, summed over those cells and checked once,
    /// then every scalar stored, so that a `vm size exceeded` trap leaves every target as it was.
    private void emitWholeScalarAssignment(BoundStatement.ScalarAssignment assignment) {
        var code = context.code();
        var variables = expressions.variables();
        var targets = assignment.targets();
        var held = new int[targets.size()];
        var kinds = new TypeKind[targets.size()];
        for (var index = 0; index < targets.size(); index++) {
            var source = assignment.sources().get(index);
            expressions.emit(source);
            kinds[index] = JvmTypes.typeKindOf(source.type());
            held[index] = context.slots().reserve(kinds[index]);
            code.storeLocal(kinds[index], held[index]);
        }
        MeterEmitter.loadMeter(code, context.linkage());
        var summed = false;
        for (var index = 0; index < targets.size(); index++) {
            if (variables.accountsSize(targets.get(index))) {
                code.aload(held[index]);
                RuntimeReferences.invokeStatic(code, CompilerRuntime.METER_REFERENCE_BYTES);
                variables.readCell(targets.get(index));
                RuntimeReferences.invokeStatic(code, CompilerRuntime.METER_REFERENCE_BYTES);
                // Stack: meter, [sum,] new bytes, old bytes -> meter, [sum,] change.
                code.lsub();
                if (summed) {
                    code.ladd();
                }
                summed = true;
            }
        }
        // Stack: meter, the store's change of the VM's size.
        RuntimeReferences.invokeVirtual(code, CompilerRuntime.METER_CHANGE);
        for (var index = 0; index < targets.size(); index++) {
            var target = targets.get(index);
            if (target instanceof ScalarPlace.LocalPlace(var variable)) {
                code.loadLocal(kinds[index], held[index]);
                code.storeLocal(kinds[index], context.slots().slotOf(variable));
            } else {
                variables.loadCellOf(target);
                code.loadLocal(kinds[index], held[index]);
                variables.storeInLoadedCellChecked(target);
            }
        }
    }

    /// Returns how many targets of `assignment` are cells whose store changes the VM's size, none in an unmetered
    /// compile.
    private int accountedTargets(BoundStatement.ScalarAssignment assignment) {
        var accounted = 0;
        for (var target : assignment.targets()) {
            if (expressions.variables().accountsSize(target)) {
                accounted++;
            }
        }
        return accounted;
    }

    private void emitBranching(BoundStatement.Branching branching) {
        switch (branching) {
            case BoundStatement.If ifStatement -> controlFlow.emitIfStatement(ifStatement);
            case BoundStatement.MatchStatement match -> throw notLowered(match);
        }
    }

    private void emitLooping(BoundStatement.Looping looping) {
        switch (looping) {
            case BoundStatement.Loop loop -> controlFlow.emitLoop(loop);
            case BoundStatement.While whileLoop -> throw notLowered(whileLoop);
            case BoundStatement.CollectionLoop loop -> collectionLoops.emit(loop);
            case BoundStatement.For forLoop -> throw notLowered(forLoop);
            case BoundStatement.CollectionFor forLoop -> throw notLowered(forLoop);
        }
    }

    private static IllegalStateException notLowered(BoundStatement statement) {
        return new IllegalStateException("code generation reached a statement lowering removes: " + statement);
    }
}
