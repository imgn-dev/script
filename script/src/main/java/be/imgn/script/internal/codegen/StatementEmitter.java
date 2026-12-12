package be.imgn.script.internal.codegen;

import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.ScalarPlace;
import be.imgn.script.internal.semantics.Type;
import java.lang.classfile.TypeKind;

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

    void emit(BoundStatement statement) {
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
            case BoundStatement.FieldStore _, BoundStatement.Discard _, BoundStatement.ElementStore _ ->
                throw notLowered(statement);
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
            case BoundStatement.RegisterWrite write -> expressions.registers().emitWrite(write);
            case BoundStatement.LoweredMatch match -> matches.emit(match);
            case BoundStatement.MaterialisedCall call -> expressions.java().emitMaterialised(call);
            case BoundStatement.ColumnWrite write -> expressions.collections().emitColumnWrite(write);
            case BoundStatement.ExitCleanup cleanup -> expressions.collections().emitExitCleanup(cleanup);
        }
    }

    /// Emits the assignment of a whole compound value (milestone 4 design 7.5, rule 4): every source is pushed, left
    /// to right, each after the cell it goes to when its target is a module or global variable's, then each is
    /// stored into its target, last first, so that no source reads a target already written.
    private void emitScalarAssignment(BoundStatement.ScalarAssignment assignment) {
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

    private void emitBranching(BoundStatement.Branching branching) {
        switch (branching) {
            case BoundStatement.If ifStatement -> controlFlow.emitIf(ifStatement.arms(), ifStatement.elseBlock());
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
