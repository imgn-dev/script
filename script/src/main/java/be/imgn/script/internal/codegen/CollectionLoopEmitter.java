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
/// length and the columns the body reads or writes at the loop's index are read once into hidden locals, then the
/// index runs from 0 while it is below the length, the body's uses of those columns load the hoisted arrays, and
/// `continue` goes to the index's `iinc`. A loop over a map runs over its entry count, hoists its `removed` array
/// too, and skips the removed entries as `continue` would.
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
/// The hoisted columns stay valid for the whole loop: lowering keeps the storage unchanged while it runs, or, for a
/// `for var` loop, pins it, so that its columns are never replaced (milestone 5 design 3.2). A loop of a coroutine
/// whose body suspends keeps no JVM local across a suspension but its frame variables, so it hoists nothing
/// (milestone 10 design 4.4).
final class CollectionLoopEmitter {

    private final EmissionContext context;
    private final ControlFlowEmitter controlFlow;

    CollectionLoopEmitter(EmissionContext context, ControlFlowEmitter controlFlow) {
        this.context = context;
        this.controlFlow = controlFlow;
    }

    void emit(BoundStatement.CollectionLoop loop) {
        if (CoroutineEmitter.suspends(loop.body())) {
            emitHeld(loop);
            return;
        }
        var code = context.code();
        var slots = context.slots();
        slots.enterBlock();
        var storage = slots.slotOf(loop.storage());
        var storageClass = JvmTypes.descriptorOf(loop.storage().type());
        var isMap = storageClass.equals(CompilerRuntime.MAP_STORAGE);
        var length = slots.reserve(TypeKind.INT);
        code.aload(storage);
        // A map's counter runs over its entries, the removed ones included.
        RuntimeReferences.invokeVirtual(
                code, isMap ? CompilerRuntime.MAP_STORAGE_ENTRY_COUNT : CompilerRuntime.COLUMN_STORAGE_LENGTH);
        // Stack: length.
        code.istore(length);
        var removed = isMap ? hoistRemoved(storage) : EmissionContext.NOT_HOISTED;
        var hoisted = new HashMap<BoundExpression.ColumnAccess, Integer>();
        for (var column : hoistedColumns(loop)) {
            var slot = slots.reserve(TypeKind.REFERENCE);
            code.aload(storage);
            code.loadConstant(column.number());
            RuntimeReferences.invokeVirtual(code, CollectionEmitter.accessorOf(column.kind(), storageClass));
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
        var chunks = context.chargeLoop(loop, loop.body(), iterations(isMap, storage, length));
        code.labelBinding(head);
        code.iload(index);
        code.iload(length);
        // Stack: index, length.
        code.if_icmpge(labels.exit());
        if (isMap) {
            code.aload(removed);
            code.iload(index);
            // Stack: removed, index.
            code.baload();
            code.ifne(labels.continueLabel());
        }
        // A map's chunks count its live entries only.
        if (chunks != null) {
            chunks.count(code);
        }
        controlFlow.emitBlock(loop.body());
        if (isMap || loop.body().completesNormally() || hasContinue(loop)) {
            code.labelBinding(labels.continueLabel());
            code.iinc(index, 1);
            code.goto_(head);
        }
        code.labelBinding(labels.exit());
        context.restoreColumns(loop.storage(), enclosing);
        slots.exitBlock();
    }

    /// Emits `loop`, a loop of a coroutine whose body suspends (milestone 10 design 4.4): its storage and index are
    /// frame variables, and no other JVM local survives a suspension, so it hoists nothing; the head reads the
    /// length, and a map's `removed` array, at each iteration, and the body reads its columns where it uses them.
    /// The storage, which the loop holds, never changes, so each read finds what the first one would have.
    ///
    /// ```
    ///     iconst_0; istore index
    /// head:
    ///     iload index; aload storage; invokevirtual length()I; if_icmpge exit
    ///     ...body...
    /// next:
    ///     iinc index 1; goto head
    /// exit:
    /// ```
    private void emitHeld(BoundStatement.CollectionLoop loop) {
        var code = context.code();
        var slots = context.slots();
        slots.enterBlock();
        var storage = slots.slotOf(loop.storage());
        var isMap = JvmTypes.descriptorOf(loop.storage().type()).equals(CompilerRuntime.MAP_STORAGE);
        var index = slots.declare(loop.index());
        code.iconst_0();
        code.istore(index);
        slots.startScope(loop.index());
        var head = code.newLabel();
        var labels = new EmissionContext.LoopLabels(
                code.newLabel(), code.newLabel(), CleanupHandlerEmitter.slotsLeftBy(slots, loop), slots.blockDepth());
        context.registerLoop(loop.target(), labels);
        var chunks = context.chargeLoop(loop, loop.body(), null);
        code.labelBinding(head);
        code.iload(index);
        code.aload(storage);
        RuntimeReferences.invokeVirtual(
                code, isMap ? CompilerRuntime.MAP_STORAGE_ENTRY_COUNT : CompilerRuntime.COLUMN_STORAGE_LENGTH);
        // Stack: index, length.
        code.if_icmpge(labels.exit());
        if (isMap) {
            code.aload(storage);
            RuntimeReferences.invokeVirtual(code, CompilerRuntime.MAP_STORAGE_REMOVED_COLUMN);
            code.iload(index);
            // Stack: removed, index.
            code.baload();
            code.ifne(labels.continueLabel());
        }
        if (chunks != null) {
            chunks.count(code);
            context.startChunks(chunks);
        }
        controlFlow.emitBlock(loop.body());
        if (chunks != null) {
            context.endChunks();
        }
        if (isMap || loop.body().completesNormally() || hasContinue(loop)) {
            code.labelBinding(labels.continueLabel());
            code.iinc(index, 1);
            code.goto_(head);
        }
        code.labelBinding(labels.exit());
        slots.exitBlock();
    }

    /// Returns what pushes the iterations of a loop over the storage in the slot `storage`, as a `long`: its length,
    /// in the slot `length`, or a map's live entries, without the removed ones its counter runs over.
    private Runnable iterations(boolean isMap, int storage, int length) {
        var code = context.code();
        return () -> {
            if (isMap) {
                code.aload(storage);
                RuntimeReferences.invokeVirtual(code, CompilerRuntime.MAP_STORAGE_LENGTH);
            } else {
                code.iload(length);
            }
            // Stack: the iterations.
            code.i2l();
        };
    }

    /// Reads the `removed` array of the map in `storage` into a slot of its own, and returns that slot: the loop skips
    /// the removed entries (design 5.2).
    private int hoistRemoved(int storage) {
        var code = context.code();
        var slot = context.slots().reserve(TypeKind.REFERENCE);
        code.aload(storage);
        RuntimeReferences.invokeVirtual(code, CompilerRuntime.MAP_STORAGE_REMOVED_COLUMN);
        // Stack: removed.
        code.astore(slot);
        return slot;
    }

    /// Returns the columns of the loop's storage that its body reads or writes at the loop's index, in the order of
    /// their first use: those the loop hoists. A `for var` loop writes through its alias.
    static List<BoundExpression.ColumnAccess> hoistedColumns(BoundStatement.CollectionLoop loop) {
        var columns = new ArrayList<BoundExpression.ColumnAccess>();
        var walker = new BoundTreeWalker(
                statement -> {
                    if (statement instanceof BoundStatement.ColumnWrite write) {
                        addIfAtIndex(loop, write.storage(), write.index(), write.column(), columns);
                    }
                },
                expression -> {
                    if (expression instanceof BoundExpression.ColumnRead read) {
                        addIfAtIndex(loop, read.storage(), read.index(), read.column(), columns);
                    }
                });
        walker.walk(new BoundStatement.BlockStatement(loop.body()));
        return columns;
    }

    /// Adds `column` to `columns` if it is not there yet, and the use of it is of the loop's storage at its index.
    private static void addIfAtIndex(
            BoundStatement.CollectionLoop loop,
            BoundExpression storage,
            BoundExpression index,
            BoundExpression.ColumnAccess column,
            List<BoundExpression.ColumnAccess> columns) {
        if (storage instanceof BoundExpression.LocalRead storageRead
                && storageRead.variable() == loop.storage()
                && index instanceof BoundExpression.LocalRead indexRead
                && indexRead.variable() == loop.index()
                && !columns.contains(column)) {
            columns.add(column);
        }
    }

    /// Returns whether the body of `loop` holds a `continue` of it.
    private static boolean hasContinue(BoundStatement.CollectionLoop loop) {
        return loop.target().hasReachableContinue() && LoopJumps.continues(loop.body(), loop.target());
    }
}
