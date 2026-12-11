package be.imgn.script.internal.codegen;

import be.imgn.script.internal.layout.ColumnKind;
import be.imgn.script.internal.runtime.CompilerRuntime;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.Type;
import java.lang.classfile.Label;
import java.lang.classfile.TypeKind;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;

/// Emits the lowered nodes of collections (milestone 5 design 5.1, 5.4): calls of the runtime's storage, counting,
/// pin stack and borrow-check methods, the empty and new storages, the reads and writes of columns, and the
/// releases and unwinding that a jump makes.
final class CollectionEmitter {

    /// Masks a tag read from a `byte[]` column back to its unsigned value.
    private static final int TAG_MASK = 0xFF;

    private final EmissionContext context;
    private final ExpressionEmitter expressions;

    CollectionEmitter(EmissionContext context, ExpressionEmitter expressions) {
        this.context = context;
        this.expressions = expressions;
    }

    /// Emits a call of a runtime member: the pin stack first for one of its methods, then the operands, in order.
    void emitRuntimeCall(BoundExpression.RuntimeCall call) {
        if (call.onPinStack()) {
            RuntimeReferences.loadPinStack(context);
        }
        for (var operand : call.operands()) {
            expressions.emit(operand);
        }
        var member = call.member();
        if (member.kind() == CompilerRuntime.MemberKind.INSTANCE_METHOD) {
            RuntimeReferences.invokeVirtual(context.code(), member);
        } else {
            RuntimeReferences.invokeStatic(context.code(), member);
        }
    }

    /// Emits the installation's empty storage of a shape, through its linkage constant.
    void emitEmptyStorage(BoundExpression.EmptyStorage empty) {
        RuntimeReferences.loadEmptyCollection(context, empty.descriptor(), JvmTypes.descriptorOf(empty.type()));
    }

    /// Emits `ColumnStorage.create(shape, length)`, or `MapStorage.create(shape, capacity)` for a map.
    void emitNewStorage(BoundExpression.NewStorage storage) {
        RuntimeReferences.loadCollectionShape(context, storage.descriptor());
        expressions.emit(storage.length());
        // Stack: shape, length.
        RuntimeReferences.invokeStatic(
                context.code(), onStorage(CompilerRuntime.COLUMN_STORAGE_CREATE, storage.type()));
    }

    /// Emits the read of one scalar of an element: the column, loaded from its local when a collection loop hoisted
    /// it, then the index, checked if it comes from the script, then the array load, a tag masked and a reference
    /// cast to its class.
    void emitColumnRead(BoundExpression.ColumnRead read) {
        var code = context.code();
        var hoisted = context.hoistedColumn(read.storage(), read.column());
        if (hoisted == EmissionContext.NOT_HOISTED) {
            emitColumn(read.storage(), read.column());
        } else {
            code.aload(hoisted);
        }
        emitIndex(read.storage(), read.index(), read.checksIndex());
        // Stack: column, index.
        var kind = read.column().kind();
        code.arrayLoad(arrayKindOf(kind));
        // Stack: scalar.
        if (kind == ColumnKind.TAG) {
            code.sipush(TAG_MASK);
            code.iand();
        } else if (kind == ColumnKind.REFERENCE) {
            var type = JvmTypes.descriptorOf(read.type());
            if (!type.equals(ConstantDescs.CD_Object)) {
                code.checkcast(type);
            }
        }
    }

    /// Returns the kind of the elements of a column of `kind`: tags and `bool`s are in `byte[]`s.
    private static TypeKind arrayKindOf(ColumnKind kind) {
        return switch (kind) {
            case TAG, BOOL -> TypeKind.BYTE;
            case INT -> TypeKind.INT;
            case FLOAT -> TypeKind.FLOAT;
            case REFERENCE -> TypeKind.REFERENCE;
        };
    }

    /// Emits the write of one scalar of an element: the column, hoisted by the enclosing loop over the storage or
    /// fetched, the index, the value, then the array store.
    void emitColumnWrite(BoundStatement.ColumnWrite write) {
        var code = context.code();
        var hoisted = context.hoistedColumn(write.storage(), write.column());
        if (hoisted == EmissionContext.NOT_HOISTED) {
            emitColumn(write.storage(), write.column());
        } else {
            code.aload(hoisted);
        }
        emitIndex(write.storage(), write.index(), false);
        expressions.emit(write.value());
        // Stack: column, index, value.
        code.arrayStore(arrayKindOf(write.column().kind()));
    }

    /// Pushes the column `column` of `storage`, fetched by its accessor.
    private void emitColumn(BoundExpression storage, BoundExpression.ColumnAccess column) {
        var code = context.code();
        expressions.emit(storage);
        code.loadConstant(column.number());
        RuntimeReferences.invokeVirtual(code, accessorOf(column.kind(), JvmTypes.descriptorOf(storage.type())));
    }

    /// Pushes `index`, checked against the length of `storage` by `checkIndex` when `checks`.
    private void emitIndex(BoundExpression storage, BoundExpression index, boolean checks) {
        var code = context.code();
        if (checks) {
            expressions.emit(storage);
            expressions.emit(index);
            // Stack: column, storage, index.
            RuntimeReferences.invokeVirtual(code, CompilerRuntime.COLUMN_STORAGE_CHECK_INDEX);
        } else {
            expressions.emit(index);
        }
    }

    /// Returns the accessor of the columns of `kind` of the storage class `storageClass`.
    static CompilerRuntime.RuntimeMember accessorOf(ColumnKind kind, ClassDesc storageClass) {
        return CompilerRuntime.forStorage(accessorOf(kind), storageClass);
    }

    /// Returns the accessor of the columns of `kind` of a `ColumnStorage`.
    private static CompilerRuntime.RuntimeMember accessorOf(ColumnKind kind) {
        return switch (kind) {
            case TAG -> CompilerRuntime.COLUMN_STORAGE_TAG_COLUMN;
            case BOOL -> CompilerRuntime.COLUMN_STORAGE_BOOL_COLUMN;
            case INT -> CompilerRuntime.COLUMN_STORAGE_INT_COLUMN;
            case FLOAT -> CompilerRuntime.COLUMN_STORAGE_FLOAT_COLUMN;
            case REFERENCE -> CompilerRuntime.COLUMN_STORAGE_REFERENCE_COLUMN;
        };
    }

    /// Returns `release` of the storage class `storageClass`.
    static CompilerRuntime.RuntimeMember releaseOf(ClassDesc storageClass) {
        return CompilerRuntime.forStorage(CompilerRuntime.COLUMN_STORAGE_RELEASE, storageClass);
    }

    /// Returns `member`, a member of `ColumnStorage`, or its counterpart on the storage class of `type`.
    static CompilerRuntime.RuntimeMember onStorage(CompilerRuntime.RuntimeMember member, Type type) {
        return CompilerRuntime.forStorage(member, JvmTypes.descriptorOf(type));
    }

    /// Emits a call of a helper of a collection type (design 5.3): its operands, then `invokestatic` of the
    /// unit's helper, which the class emitter writes once the unit's methods are emitted, attributed to the
    /// line of the call, since a `toString` that `$text$n` calls may trap and the helper has no line of its
    /// own. A call of `$equals$n` turns a [StackOverflowError] the helper raises into a `call depth exceeded`
    /// trap at that line ([#emitOverflowHandler]).
    void emitHelperCall(BoundExpression.HelperCall call) {
        for (var operand : call.operands()) {
            expressions.emit(operand);
        }
        var helpers = context.collectionHelpers();
        context.markLine(call.span());
        var code = context.code();
        var start = code.newLabel();
        var end = code.newLabel();
        code.labelBinding(start);
        // Stack: the operands.
        code.invokestatic(
                context.moduleClass(),
                helpers.nameOf(call.helper(), call.collectionType()),
                helpers.typeOf(call.helper(), call.collectionType()));
        code.labelBinding(end);
        if (call.helper() == BoundExpression.CollectionHelper.EQUALS) {
            emitOverflowHandler(start, end);
        }
    }

    /// Emits the handler of the call of `$equals$n` between `start` and `end`, after it: the helper recurses as
    /// deep as the data, and the JVM keeps only the innermost frames of a [StackOverflowError], all of them the
    /// helper's, which have no line. The helper runs no script code and changes nothing, so the handler, in the
    /// comparison's frame, throws a `call depth exceeded` trap made there, whose innermost script frame is the
    /// comparison's line. The sandbox audit admits exactly this handler for a [StackOverflowError].
    private void emitOverflowHandler(Label start, Label end) {
        var code = context.code();
        var join = code.newLabel();
        var handler = code.newLabel();
        // Stack: the helper's result.
        code.goto_(join);
        code.labelBinding(handler);
        // Stack: overflow -> trap.
        RuntimeReferences.invokeStatic(code, CompilerRuntime.OVERFLOWS_TRAP);
        code.athrow();
        code.labelBinding(join);
        code.exceptionCatch(start, end, handler, CompilerRuntime.STACK_OVERFLOW_ERROR);
    }

    /// Emits what a jump leaves behind (design 5.4 rule 4): the release of each counted slot of the blocks it
    /// leaves, each set to `null` by the release's result, then the pin stack unwound to the outermost depth
    /// recorded in them.
    void emitExitCleanup(BoundStatement.ExitCleanup cleanup) {
        var code = context.code();
        var slots = context.slots();
        var target = cleanup.target();
        var labels = target == null ? null : context.labelsOf(target);
        var released = labels == null ? slots.pool() : labels.counted();
        for (var slot : released) {
            code.aload(slot);
            RuntimeReferences.invokeStatic(code, releaseOf(slots.storageClassOf(slot)));
            code.astore(slot);
        }
        var depth = slots.outermostPinDepth(labels == null ? 0 : labels.blockDepth());
        if (depth >= 0) {
            RuntimeReferences.loadPinStack(context);
            code.iload(depth);
            RuntimeReferences.invokeVirtual(code, CompilerRuntime.PIN_STACK_UNWIND_TO);
        }
    }
}
