package be.imgn.script.internal.codegen;

import be.imgn.script.internal.runtime.CompilerRuntime;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.BoundTreeWalker;
import be.imgn.script.internal.semantics.LoopJumps;
import java.lang.classfile.TypeKind;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

/// Emits a collection loop (milestone 5 design 5.2) as a plain counted loop, which C2 recognises: the storage's
/// length and the columns the body reads at the loop's index are read once into hidden locals, then the index runs
/// from 0 while it is below the length, the body's reads of those columns load the hoisted arrays, and `continue`
/// goes to the index's `iinc`.
///
/// ```
///     aload storage; invokevirtual length()I; istore length
///     aload storage; iconst_0; invokevirtual floatColumn(I)[F; astore column    // each column the body reads
///     iconst_0; istore index
/// head:
///     iload index; iload length; if_icmpge exit
///     ...body...
/// next:
///     iinc index 1; goto head
/// exit:
/// ```
///
/// The hoisted columns stay valid for the whole loop: lowering keeps the storage unchanged while it runs.
final class CollectionLoopEmitter {

    private final EmissionContext context;
    private final ControlFlowEmitter controlFlow;

    CollectionLoopEmitter(EmissionContext context, ControlFlowEmitter controlFlow) {
        this.context = context;
        this.controlFlow = controlFlow;
    }

    void emit(BoundStatement.CollectionLoop loop) {
        var code = context.code();
        var slots = context.slots();
        slots.enterBlock();
        var storage = slots.slotOf(loop.storage());
        var length = slots.reserve(TypeKind.INT);
        code.aload(storage);
        RuntimeReferences.invokeVirtual(code, CompilerRuntime.COLUMN_STORAGE_LENGTH);
        // Stack: length.
        code.istore(length);
        var hoisted = new HashMap<BoundExpression.ColumnAccess, Integer>();
        for (var column : hoistedColumns(loop)) {
            var slot = slots.reserve(TypeKind.REFERENCE);
            code.aload(storage);
            code.loadConstant(column.number());
            RuntimeReferences.invokeVirtual(code, CollectionEmitter.accessorOf(column.kind()));
            // Stack: column.
            code.astore(slot);
            hoisted.put(column, slot);
        }
        var index = slots.declare(loop.index());
        code.iconst_0();
        code.istore(index);
        slots.startScope(loop.index());
        var head = code.newLabel();
        var labels = new EmissionContext.LoopLabels(
                code.newLabel(), code.newLabel(), CleanupHandlerEmitter.slotsLeftBy(slots, loop), slots.blockDepth());
        context.registerLoop(loop.target(), labels);
        var enclosing = context.hoistColumns(loop.storage(), hoisted);
        code.labelBinding(head);
        code.iload(index);
        code.iload(length);
        // Stack: index, length.
        code.if_icmpge(labels.exit());
        controlFlow.emitBlock(loop.body());
        if (loop.body().completesNormally() || hasContinue(loop)) {
            code.labelBinding(labels.continueLabel());
            code.iinc(index, 1);
            code.goto_(head);
        }
        code.labelBinding(labels.exit());
        context.restoreColumns(loop.storage(), enclosing);
        slots.exitBlock();
    }

    /// Returns the columns of the loop's storage that its body reads at the loop's index, in the order of their
    /// first read: those the loop hoists.
    static List<BoundExpression.ColumnAccess> hoistedColumns(BoundStatement.CollectionLoop loop) {
        var columns = new ArrayList<BoundExpression.ColumnAccess>();
        var walker = new BoundTreeWalker(_ -> {}, expression -> {
            if (expression instanceof BoundExpression.ColumnRead read
                    && read.storage() instanceof BoundExpression.LocalRead storage
                    && storage.variable() == loop.storage()
                    && read.index() instanceof BoundExpression.LocalRead index
                    && index.variable() == loop.index()
                    && !columns.contains(read.column())) {
                columns.add(read.column());
            }
        });
        walker.walk(new BoundStatement.BlockStatement(loop.body()));
        return columns;
    }

    /// Returns whether the body of `loop` holds a `continue` of it.
    private static boolean hasContinue(BoundStatement.CollectionLoop loop) {
        return loop.target().hasReachableContinue() && LoopJumps.continues(loop.body(), loop.target());
    }
}
