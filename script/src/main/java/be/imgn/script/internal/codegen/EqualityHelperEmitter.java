package be.imgn.script.internal.codegen;

import be.imgn.script.internal.layout.ColumnKind;
import be.imgn.script.internal.runtime.CompilerRuntime;
import be.imgn.script.internal.semantics.BoundExpression.CollectionHelper;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.BuiltinVariants;
import be.imgn.script.internal.semantics.CollectionType;
import be.imgn.script.internal.semantics.MapType;
import be.imgn.script.internal.semantics.NullableType;
import be.imgn.script.internal.semantics.OptionType;
import be.imgn.script.internal.semantics.ResultType;
import be.imgn.script.internal.semantics.StructType;
import be.imgn.script.internal.semantics.SumType;
import be.imgn.script.internal.semantics.Type;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.Label;
import java.lang.classfile.TypeKind;
import java.lang.constant.ConstantDescs;
import java.util.ArrayList;
import java.util.List;

/// Emits `$equals$n` of a collection type (milestone 5 design 1.6, 5.3): whether two storages hold equal
/// collections, stopping at the first difference. Arrays and lists compare their lengths, then their elements in
/// order; maps their lengths, then each live entry of the first with the entry of its key in the second, found by
/// `$find$n`. Elements and values are compared by their type, as `==` compares two values of it outside a collection:
/// a struct field by field, a sum type, an `Option` or a `Result` by tag, then the fields of the variant both have,
/// so that a pool slot shared by variants of different collection types is compared with its variant's own type.
///
/// ```
/// $equals$n(a, b):
///     if a == null: return b == null      (the unused slot of a variant holding a collection)
///     if b == null || a.length() != b.length(): return false
///     columns of a and b hoisted
///     for i in 0..length: if element i of a differs from element i of b: return false
///     return true
/// ```
final class EqualityHelperEmitter {

    private final HelperUnit unit;
    private final CodeBuilder code;
    private final CollectionType type;
    private final Label differs;

    EqualityHelperEmitter(HelperUnit unit, CodeBuilder code, CollectionType type) {
        this.unit = unit;
        this.code = code;
        this.type = type;
        this.differs = code.newLabel();
    }

    void emit() {
        unit.enterDepth(code, type);
        var left = code.parameterSlot(0);
        var right = code.parameterSlot(1);
        emitNullTests(left, right);
        var storageClass = JvmTypes.descriptorOf(type);
        var lengthMember = CollectionEmitter.onStorage(CompilerRuntime.COLUMN_STORAGE_LENGTH, type);
        var length = code.allocateLocal(TypeKind.INT);
        code.aload(left);
        RuntimeReferences.invokeVirtual(code, lengthMember);
        code.istore(length);
        code.iload(length);
        code.aload(right);
        RuntimeReferences.invokeVirtual(code, lengthMember);
        // Stack: the two lengths.
        code.if_icmpne(differs);
        var columns = unit.columnsOf(type);
        var leftColumns = HoistedColumns.hoist(code, left, storageClass, columns);
        var rightColumns = HoistedColumns.hoist(code, right, storageClass, columns);
        if (type instanceof MapType map) {
            emitEntries(map, left, right, leftColumns, rightColumns);
        } else {
            emitElements(length, leftColumns, rightColumns);
        }
        code.iconst_1();
        unit.emitReturn(code, type, TypeKind.INT);
        code.labelBinding(differs);
        code.iconst_0();
        unit.emitReturn(code, type, TypeKind.INT);
    }

    /// Emits the tests of a `null` storage, which only the unused slots of variants hold, equal only to `null`.
    private void emitNullTests(int left, int right) {
        var leftPresent = code.newLabel();
        code.aload(left);
        code.ifnonnull(leftPresent);
        code.aload(right);
        code.ifnonnull(differs);
        code.iconst_1();
        unit.emitReturn(code, type, TypeKind.INT);
        code.labelBinding(leftPresent);
        code.aload(right);
        code.ifnull(differs);
    }

    /// Emits the loop that compares the elements of two arrays or lists of `length` elements.
    private void emitElements(int length, HoistedColumns leftColumns, HoistedColumns rightColumns) {
        var index = code.allocateLocal(TypeKind.INT);
        var end = code.newLabel();
        code.iconst_0();
        code.istore(index);
        var chunks = unit.startChunks(code);
        var loop = code.newBoundLabel();
        code.iload(index);
        code.iload(length);
        code.if_icmpge(end);
        HelperUnit.count(code, chunks);
        var positions = HoistedColumns.positions(0, leftColumns.size());
        new Comparison(new Side(leftColumns, index), new Side(rightColumns, index))
                .compare(type.elementType(), positions);
        code.iinc(index, 1);
        code.goto_(loop);
        code.labelBinding(end);
    }

    /// Emits the loop over the entries of the left map that compares each live one with the right map's entry of
    /// the same key, found by `$find$n`: an absent key differs.
    private void emitEntries(
            MapType map, int left, int right, HoistedColumns leftColumns, HoistedColumns rightColumns) {
        var removed = code.allocateLocal(TypeKind.REFERENCE);
        var count = code.allocateLocal(TypeKind.INT);
        var entry = code.allocateLocal(TypeKind.INT);
        var found = code.allocateLocal(TypeKind.INT);
        code.aload(left);
        RuntimeReferences.invokeVirtual(code, CompilerRuntime.MAP_STORAGE_REMOVED_COLUMN);
        code.astore(removed);
        code.aload(left);
        RuntimeReferences.invokeVirtual(code, CompilerRuntime.MAP_STORAGE_ENTRY_COUNT);
        code.istore(count);
        code.iconst_0();
        code.istore(entry);
        var chunks = unit.startChunks(code);
        var loop = code.newBoundLabel();
        var next = code.newLabel();
        var end = code.newLabel();
        code.iload(entry);
        code.iload(count);
        code.if_icmpge(end);
        code.aload(removed);
        code.iload(entry);
        code.baload();
        // Stack: whether the entry was removed.
        code.ifne(next);
        HelperUnit.count(code, chunks);
        emitFind(map, right, leftColumns, entry);
        code.istore(found);
        code.iload(found);
        code.iflt(differs);
        var keyCount = unit.columnsOf(map).keyColumns();
        var positions = HoistedColumns.positions(keyCount, leftColumns.size());
        new Comparison(new Side(leftColumns, entry), new Side(rightColumns, found)).compare(map.valueType(), positions);
        code.labelBinding(next);
        code.iinc(entry, 1);
        code.goto_(loop);
        code.labelBinding(end);
    }

    /// Pushes the entry of the right map holding the key of the left map's entry `entry`, or `-1`.
    private void emitFind(MapType map, int right, HoistedColumns leftColumns, int entry) {
        var findType = unit.helpers().typeOf(CollectionHelper.FIND, map);
        code.aload(right);
        for (var position = 0; position < findType.parameterCount() - 1; position++) {
            var parameterClass = findType.parameterType(position + 1);
            if (parameterClass.isPrimitive()) {
                leftColumns.load(code, position, entry);
            } else {
                leftColumns.loadReference(code, position, entry, parameterClass);
            }
        }
        // Stack: the right storage, the key's scalars.
        unit.invoke(code, CollectionHelper.FIND, map);
    }

    /// The columns of one storage and the local holding the entry compared.
    private record Side(HoistedColumns columns, int entry) {}

    /// The comparison of an element of the left storage with one of the right, which jumps to `differs` at the
    /// first difference.
    private final class Comparison {

        private final Side left;
        private final Side right;

        Comparison(Side left, Side right) {
            this.left = left;
            this.right = right;
        }

        /// Emits the comparison of two values of `type` whose scalars are in the columns at `positions`, in the
        /// order of `type`'s layout. The recursion is as deep as types nest, which the checker bounds.
        void compare(Type valueType, List<Integer> positions) {
            switch (valueType) {
                case CollectionType collection -> compareCollections(collection, positions.getFirst());
                case StructType struct -> compareFields(struct, positions);
                case SumType _, OptionType _, ResultType _ -> compareVariants(valueType, positions);
                case BuiltinType.UNIT -> {
                    // `()` is always equal to itself.
                }
                default -> compareScalars(valueType, positions.getFirst());
            }
        }

        private void compareCollections(CollectionType collection, int position) {
            var storageClass = JvmTypes.descriptorOf(collection);
            left.columns().loadReference(code, position, left.entry(), storageClass);
            right.columns().loadReference(code, position, right.entry(), storageClass);
            unit.invoke(code, CollectionHelper.EQUALS, collection);
            code.ifeq(differs);
        }

        private void compareFields(StructType struct, List<Integer> positions) {
            var offset = 0;
            for (var field : struct.symbol().fields()) {
                var count = unit.layouts().layoutOf(field.type()).scalarCount();
                compare(field.type(), positions.subList(offset, offset + count));
                offset += count;
            }
        }

        /// Compares the tags, then the fields of the left value's variant, selected by a test of its tag per variant.
        private void compareVariants(Type sumType, List<Integer> positions) {
            var tag = positions.getFirst();
            left.columns().load(code, tag, left.entry());
            right.columns().load(code, tag, right.entry());
            code.if_icmpne(differs);
            var done = code.newLabel();
            for (var variant = 0; variant < BuiltinVariants.variantCount(sumType); variant++) {
                var fields = BuiltinVariants.fieldsOf(sumType, variant);
                if (fields.isEmpty()) {
                    continue;
                }
                var otherVariant = code.newLabel();
                left.columns().load(code, tag, left.entry());
                code.loadConstant(variant);
                code.if_icmpne(otherVariant);
                for (var field = 0; field < fields.size(); field++) {
                    var slots = unit.layouts().fieldSlots(sumType, variant, field);
                    var fieldPositions = new ArrayList<Integer>();
                    for (var slot : slots) {
                        fieldPositions.add(positions.get(slot));
                    }
                    compare(fields.get(field).type(), fieldPositions);
                }
                code.goto_(done);
                code.labelBinding(otherVariant);
            }
            code.labelBinding(done);
        }

        /// Compares two scalars as `==` does (`docs/language/06-expressions.md` 6.3): IEEE for `f32`, content for
        /// `string` and `string?`, identity for Java references.
        private void compareScalars(Type scalarType, int position) {
            if (scalarType == BuiltinType.F32) {
                loadBoth(position);
                // `fcmpl` gives -1 for NaN, so NaN differs from everything; `-0.0` and `0.0` give 0.
                code.fcmpl();
                code.ifne(differs);
            } else if (scalarType == BuiltinType.I64) {
                loadBoth(position);
                code.lcmp();
                code.ifne(differs);
            } else if (NullableType.nonNullBase(scalarType) == BuiltinType.STRING) {
                left.columns().loadReference(code, position, left.entry(), ConstantDescs.CD_String);
                right.columns().loadReference(code, position, right.entry(), ConstantDescs.CD_String);
                RuntimeReferences.invokeRuntime(code, CompilerRuntime.STRINGS_EQUALS_NULLABLE, unit.meter());
                code.ifeq(differs);
            } else if (left.columns().kindOf(position) == ColumnKind.REFERENCE) {
                loadBoth(position);
                code.if_acmpne(differs);
            } else {
                // An `i32`, a `bool` or a tag.
                loadBoth(position);
                code.if_icmpne(differs);
            }
        }

        private void loadBoth(int position) {
            left.columns().load(code, position, left.entry());
            right.columns().load(code, position, right.entry());
        }
    }
}
