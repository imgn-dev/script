package be.imgn.script.internal.codegen;

import be.imgn.script.internal.layout.ColumnKind;
import be.imgn.script.internal.runtime.CompilerRuntime;
import be.imgn.script.internal.semantics.BoundExpression.CollectionHelper;
import be.imgn.script.internal.semantics.BuiltinStructs;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.CollectionForms;
import be.imgn.script.internal.semantics.CollectionType;
import be.imgn.script.internal.semantics.MapType;
import be.imgn.script.internal.semantics.NullableType;
import be.imgn.script.internal.semantics.StructType;
import be.imgn.script.internal.semantics.Type;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.TypeKind;
import java.lang.constant.ConstantDescs;
import java.util.List;
import java.util.Objects;

/// Emits `$text$n` of a collection type (milestone 5 design 1.6, 5.3): the text form of a storage. Each element's
/// text goes into a `String[]` of the collection's length, which `TextForms.list` joins; a map's keys and values go
/// into two, in insertion order, which `TextForms.map` joins. An `i32`, `f32` or `bool` element is written by
/// `TextForms.of`, a `string` or `string?` one quoted by `TextForms.quoted`, a built-in struct as its own text form
/// (`vec2(1.0, 2.0)`), a nested collection by its type's `$text$m`, and a struct or a sum type by its `toString`,
/// which runs script code.
///
/// ```
/// $text$n(storage):
///     texts = new String[storage.length()]; columns hoisted
///     for i in 0..length: texts[i] = the text of element i
///     return TextForms.list(texts)
/// ```
final class TextHelperEmitter {

    /// What separates the components of a built-in struct in its text form, as `VectorLowering` writes it.
    private static final String COMPONENT_SEPARATOR = ", ";

    private final HelperUnit unit;
    private final CodeBuilder code;
    private final CollectionType type;

    TextHelperEmitter(HelperUnit unit, CodeBuilder code, CollectionType type) {
        this.unit = unit;
        this.code = code;
        this.type = type;
    }

    void emit() {
        unit.enterDepth(code, type);
        var storage = code.parameterSlot(0);
        var length = code.allocateLocal(TypeKind.INT);
        code.aload(storage);
        RuntimeReferences.invokeVirtual(code, CollectionEmitter.onStorage(CompilerRuntime.COLUMN_STORAGE_LENGTH, type));
        code.istore(length);
        var columns = HoistedColumns.hoist(code, storage, JvmTypes.descriptorOf(type), unit.columnsOf(type));
        if (type instanceof MapType map) {
            emitEntries(map, storage, length, columns);
        } else {
            emitElements(length, columns);
        }
        unit.emitReturn(code, type, TypeKind.REFERENCE);
    }

    /// Emits the texts of the elements of an array or a list of `length` elements, joined.
    private void emitElements(int length, HoistedColumns columns) {
        var texts = newTexts(length);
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
        code.aload(texts);
        code.iload(index);
        emitText(type.elementType(), HoistedColumns.positions(0, columns.size()), columns, index);
        // Stack: texts, index, the element's text.
        code.aastore();
        code.iinc(index, 1);
        code.goto_(loop);
        code.labelBinding(end);
        code.aload(texts);
        RuntimeReferences.invokeRuntime(code, CompilerRuntime.TEXT_FORMS_LIST, unit.meter());
    }

    /// Emits the texts of the keys and values of the live entries of a map of `length` entries, in insertion order,
    /// joined.
    private void emitEntries(MapType map, int storage, int length, HoistedColumns columns) {
        var keys = newTexts(length);
        var values = newTexts(length);
        var removed = code.allocateLocal(TypeKind.REFERENCE);
        var count = code.allocateLocal(TypeKind.INT);
        var entry = code.allocateLocal(TypeKind.INT);
        var written = code.allocateLocal(TypeKind.INT);
        code.aload(storage);
        RuntimeReferences.invokeVirtual(code, CompilerRuntime.MAP_STORAGE_REMOVED_COLUMN);
        code.astore(removed);
        code.aload(storage);
        RuntimeReferences.invokeVirtual(code, CompilerRuntime.MAP_STORAGE_ENTRY_COUNT);
        code.istore(count);
        code.iconst_0();
        code.istore(entry);
        code.iconst_0();
        code.istore(written);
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
        var keyCount = unit.columnsOf(map).keyColumns();
        emitStore(keys, written, map.keyType(), HoistedColumns.positions(0, keyCount), columns, entry);
        emitStore(values, written, map.valueType(), HoistedColumns.positions(keyCount, columns.size()), columns, entry);
        code.iinc(written, 1);
        code.labelBinding(next);
        code.iinc(entry, 1);
        code.goto_(loop);
        code.labelBinding(end);
        code.aload(keys);
        code.aload(values);
        RuntimeReferences.invokeRuntime(code, CompilerRuntime.TEXT_FORMS_MAP, unit.meter());
    }

    /// Emits a new `String[]` of `length` texts into a local of its own; returns the local.
    private int newTexts(int length) {
        var texts = code.allocateLocal(TypeKind.REFERENCE);
        code.iload(length);
        code.anewarray(ConstantDescs.CD_String);
        code.astore(texts);
        return texts;
    }

    /// Emits the store, at the index in local `index` of the texts in local `texts`, of the text of the value of
    /// `valueType` whose scalars are in `columns` at `positions`, at the entry in local `entry`.
    private void emitStore(
            int texts, int index, Type valueType, List<Integer> positions, HoistedColumns columns, int entry) {
        code.aload(texts);
        code.iload(index);
        emitText(valueType, positions, columns, entry);
        code.aastore();
    }

    /// Pushes the text of the value of `valueType` whose scalars are in `columns` at `positions`, in the order of its
    /// layout, at the entry in local `entry`.
    private void emitText(Type valueType, List<Integer> positions, HoistedColumns columns, int entry) {
        if (valueType instanceof CollectionType collection) {
            columns.loadReference(code, positions.getFirst(), entry, JvmTypes.descriptorOf(collection));
            unit.invoke(code, CollectionHelper.TEXT, collection);
        } else if (BuiltinStructs.isBuiltin(valueType)) {
            emitBuiltinStructText((StructType) valueType, positions, columns, entry);
        } else if (CollectionForms.toStringOf(valueType) != null) {
            emitToString(valueType, positions, columns, entry);
        } else {
            emitScalarText(valueType, positions.getFirst(), columns, entry);
        }
    }

    /// Pushes the text of a scalar: `TextForms.of` for an `i32`, an `f32` or a `bool`, `TextForms.quoted` for a
    /// `string` or a `string?`.
    private void emitScalarText(Type scalarType, int position, HoistedColumns columns, int entry) {
        if (NullableType.nonNullBase(scalarType) == BuiltinType.STRING) {
            columns.loadReference(code, position, entry, ConstantDescs.CD_String);
            RuntimeReferences.invokeRuntime(code, CompilerRuntime.TEXT_FORMS_QUOTED, unit.meter());
            return;
        }
        columns.load(code, position, entry);
        var member = switch (columns.kindOf(position)) {
            case FLOAT -> CompilerRuntime.TEXT_FORM_OF_F32;
            case LONG -> CompilerRuntime.TEXT_FORM_OF_I64;
            case BOOL -> CompilerRuntime.TEXT_FORM_OF_BOOL;
            default -> CompilerRuntime.TEXT_FORM_OF_I32;
        };
        RuntimeReferences.invokeStatic(code, member);
    }

    /// Pushes the text of a struct or a sum type: the result of its `toString`, called with its scalars.
    private void emitToString(Type valueType, List<Integer> positions, HoistedColumns columns, int entry) {
        var method = Objects.requireNonNull(CollectionForms.toStringOf(valueType), "a type without a text form");
        var scalars = unit.layouts().layoutOf(valueType).scalars();
        for (var index = 0; index < positions.size(); index++) {
            var position = positions.get(index);
            if (columns.kindOf(position) == ColumnKind.REFERENCE) {
                columns.loadReference(code, position, entry, scalars.get(index).jvmClass());
            } else {
                columns.load(code, position, entry);
            }
        }
        // Stack: the value's scalars, `self` of its `toString`.
        unit.invoke(code, method);
    }

    /// Pushes the text form of a built-in struct (milestone 4 design 6.1): its name and its components, each as an
    /// `f32` is written, joined by `Strings.interpolate`: `vec3(1.0, 0.1, 1.0E10)`.
    private void emitBuiltinStructText(StructType struct, List<Integer> positions, HoistedColumns columns, int entry) {
        var pieceCount = 2 * positions.size() + 1;
        code.loadConstant(pieceCount);
        code.anewarray(ConstantDescs.CD_String);
        for (var piece = 0; piece < pieceCount; piece++) {
            code.dup();
            code.loadConstant(piece);
            if (piece % 2 == 1) {
                columns.load(code, positions.get(piece / 2), entry);
                RuntimeReferences.invokeStatic(code, CompilerRuntime.TEXT_FORM_OF_F32);
            } else {
                code.loadConstant(textBetween(struct, piece, pieceCount));
            }
            // Stack: texts, texts, piece, its text.
            code.aastore();
        }
        RuntimeReferences.invokeRuntime(code, CompilerRuntime.STRINGS_INTERPOLATE_ARRAY, unit.meter());
    }

    /// Returns the text of piece `piece`, an even one, of a built-in struct's text form of `pieceCount` pieces.
    private static String textBetween(StructType struct, int piece, int pieceCount) {
        if (piece == 0) {
            return struct.symbol().name() + "(";
        }
        return piece == pieceCount - 1 ? ")" : COMPONENT_SEPARATOR;
    }
}
