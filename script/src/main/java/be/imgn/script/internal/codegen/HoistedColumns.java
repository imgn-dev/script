package be.imgn.script.internal.codegen;

import be.imgn.script.internal.layout.ColumnKind;
import be.imgn.script.internal.layout.ColumnLayout;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.TypeKind;
import java.lang.constant.ClassDesc;
import java.util.ArrayList;
import java.util.List;

/// The columns of a storage that a collection helper reads (milestone 5 design 5.3), each fetched once by its
/// accessor into a local of the helper, as a loop hoists them (design 5.2), and read at an entry held by a local.
final class HoistedColumns {

    /// The mask that reads a tag column's byte without its sign.
    private static final int TAG_MASK = 0xFF;

    private final ColumnLayout columns;
    private final List<Integer> slots;

    private HoistedColumns(ColumnLayout columns, List<Integer> slots) {
        this.columns = columns;
        this.slots = slots;
    }

    /// Emits the fetch of each of `columns` of the storage of class `storageClass` in local `storage` into a local
    /// of its own; returns them.
    static HoistedColumns hoist(CodeBuilder code, int storage, ClassDesc storageClass, ColumnLayout columns) {
        var slots = new ArrayList<Integer>();
        for (var column : columns.columns()) {
            var slot = code.allocateLocal(TypeKind.REFERENCE);
            code.aload(storage);
            code.loadConstant(column.number());
            RuntimeReferences.invokeVirtual(code, CollectionEmitter.accessorOf(column.kind(), storageClass));
            code.astore(slot);
            slots.add(slot);
        }
        return new HoistedColumns(columns, List.copyOf(slots));
    }

    /// Pushes the scalar of column `position` at the entry in local `entry`: a tag without its sign, a reference as
    /// an `Object`.
    void load(CodeBuilder code, int position, int entry) {
        var kind = columns.columns().get(position).kind();
        code.aload(slots.get(position));
        code.iload(entry);
        code.arrayLoad(arrayKindOf(kind));
        if (kind == ColumnKind.TAG) {
            code.loadConstant(TAG_MASK);
            code.iand();
        }
    }

    /// Pushes the reference of column `position` at the entry in local `entry`, cast to `jvmClass`.
    void loadReference(CodeBuilder code, int position, int entry, ClassDesc jvmClass) {
        load(code, position, entry);
        code.checkcast(jvmClass);
    }

    /// Returns the number of columns.
    int size() {
        return slots.size();
    }

    /// Returns the kind of column `position`.
    ColumnKind kindOf(int position) {
        return columns.columns().get(position).kind();
    }

    /// Returns the positions `from` to `to`, excluded, of columns or scalars.
    static List<Integer> positions(int from, int to) {
        var positions = new ArrayList<Integer>();
        for (var position = from; position < to; position++) {
            positions.add(position);
        }
        return positions;
    }

    /// Returns the kind of the elements of a column of `kind`: tags and `bool`s are in `byte[]`s.
    static TypeKind arrayKindOf(ColumnKind kind) {
        return switch (kind) {
            case TAG, BOOL -> TypeKind.BYTE;
            case INT -> TypeKind.INT;
            case FLOAT -> TypeKind.FLOAT;
            case REFERENCE -> TypeKind.REFERENCE;
        };
    }
}
