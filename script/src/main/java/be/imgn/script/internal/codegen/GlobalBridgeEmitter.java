package be.imgn.script.internal.codegen;

import be.imgn.script.internal.java.JavaClasses;
import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.layout.Scalar;
import be.imgn.script.internal.runtime.CompilerRuntime;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.BuiltinVariants;
import be.imgn.script.internal.semantics.JavaClassType;
import be.imgn.script.internal.semantics.OptionType;
import be.imgn.script.internal.semantics.StructType;
import be.imgn.script.internal.semantics.Type;
import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.TypeKind;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.List;

/// Generates the class of the bridge unit of a global variable of a struct type (milestone 4 design 8.3): a public
/// final class with no fields and no constructor, whose linkage list is the variable's cells, one per scalar of the
/// struct's layout, in layout order. It has two public static methods, which the host calls through proxies:
///
/// - `get$host()R` reads every cell into a local, then builds the record `R` from the locals, nested records first,
///   each into a local of its own: no record's code runs between two cell reads. A nullable nested record is `null`
///   when the tag of its `Option` is that of `None`.
/// - `set$host(R)V` calls every accessor of the record, recursively, into locals, checking each non-null reference
///   component as any record from Java is, then writes every cell: an accessor that throws leaves every cell as it
///   was. A `null` nullable nested record writes the tag of `None` and neutral values in the other slots of its
///   `Option`.
///
/// No call is covered by a handler: the bridges run no script code, so an exception of a record's constructor or
/// accessor propagates to the host unchanged (design 10.3). A `null` non-null component traps with `java returned
/// null`, as it does when the record crosses into a script.
public final class GlobalBridgeEmitter {

    /// The name of the method that reads the variable.
    public static final String GETTER_NAME = "get$host";

    /// The name of the method that writes the variable.
    public static final String SETTER_NAME = "set$host";

    /// Joins the variable's path and a scalar's path in the name of a cell's linkage constant.
    private static final String PATH_SEPARATOR = "$";

    private static final int PUBLIC_STATIC = ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC;

    private final CodeBuilder code;
    private final Layouts layouts;
    private final List<Scalar> scalars;
    private final String constantPrefix;

    /// The local slot of each scalar, by its index in the layout.
    private final List<Integer> scalarSlots = new ArrayList<>();

    private GlobalBridgeEmitter(CodeBuilder code, Layouts layouts, StructType type, String path) {
        this.code = code;
        this.layouts = layouts;
        this.scalars = layouts.layoutOf(type).scalars();
        this.constantPrefix = VariableEmitter.constantNameOf(path) + PATH_SEPARATOR;
    }

    /// Returns the class `className` of the bridge unit of the global variable `path` of the struct `type`, which
    /// the host sees as `recordClass`, on an engine declaring `javaClasses`.
    public static byte[] emit(
            String className, String path, StructType type, Class<?> recordClass, JavaClasses javaClasses) {
        var record = describe(recordClass);
        var layouts = new Layouts();
        return ModuleClassEmitter.build(
                className,
                "the bridge of global variable '" + path + "'",
                javaClasses,
                classBuilder -> classBuilder
                        .withVersion(ClassFile.JAVA_25_VERSION, 0)
                        .withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL | ClassFile.ACC_SUPER)
                        .withMethodBody(
                                GETTER_NAME,
                                MethodTypeDesc.of(record),
                                PUBLIC_STATIC,
                                code -> new GlobalBridgeEmitter(code, layouts, type, path)
                                        .emitGetter(type, recordClass))
                        .withMethodBody(
                                SETTER_NAME,
                                MethodTypeDesc.of(ConstantDescs.CD_void, record),
                                PUBLIC_STATIC,
                                code -> new GlobalBridgeEmitter(code, layouts, type, path)
                                        .emitSetter(type, recordClass)));
    }

    /// Emits `get$host`: every cell read into its local, then the record built and returned.
    private void emitGetter(StructType type, Class<?> recordClass) {
        for (var index = 0; index < scalars.size(); index++) {
            var scalar = scalars.get(index);
            var cell = VariableEmitter.cellClassOf(scalar.type());
            // Stack: cell.
            RuntimeReferences.loadLinkageEntry(code, index, constantNameOf(scalar), cell.type());
            // Stack: value.
            RuntimeReferences.invokeVirtual(code, cell.get());
            var castClass = VariableEmitter.castClassOf(scalar.type());
            if (castClass != null) {
                // Stack: value, as an Object -> value, of its class.
                code.checkcast(castClass);
            }
            var slot = code.allocateLocal(kindOf(scalar.type()));
            // Stack: empty.
            code.storeLocal(kindOf(scalar.type()), slot);
            scalarSlots.add(slot);
        }
        pushRecord(type, recordClass, allScalars());
        // Stack: record -> empty.
        code.areturn();
    }

    /// Emits `set$host`: every component of the record, its parameter, read into the locals of its scalars, then
    /// every cell written.
    private void emitSetter(StructType type, Class<?> recordClass) {
        for (var scalar : scalars) {
            scalarSlots.add(code.allocateLocal(kindOf(scalar.type())));
        }
        readRecord(code.parameterSlot(0), type, recordClass, allScalars());
        for (var index = 0; index < scalars.size(); index++) {
            var scalar = scalars.get(index);
            var cell = VariableEmitter.cellClassOf(scalar.type());
            // Stack: cell.
            RuntimeReferences.loadLinkageEntry(code, index, constantNameOf(scalar), cell.type());
            // Stack: cell, value.
            code.loadLocal(kindOf(scalar.type()), scalarSlots.get(index));
            // Stack: empty.
            RuntimeReferences.invokeVirtual(code, cell.set());
        }
        code.return_();
    }

    /// Pushes the record of `recordClass` of the struct `type` whose scalars are those of the layout indices
    /// `indices`: each nested record is built first into a local, then the record's constructor takes its
    /// components from the locals.
    private void pushRecord(StructType type, Class<?> recordClass, List<Integer> indices) {
        var fields = type.symbol().fields();
        var components = recordClass.getRecordComponents();
        var componentSlots = new ArrayList<Integer>();
        var offset = 0;
        for (var fieldIndex = 0; fieldIndex < fields.size(); fieldIndex++) {
            var fieldType = fields.get(fieldIndex).type();
            var count = layouts.layoutOf(fieldType).scalarCount();
            var fieldIndices = indices.subList(offset, offset + count);
            offset += count;
            var componentClass = components[fieldIndex].getType();
            componentSlots.add(
                    switch (fieldType) {
                        case OptionType option -> storeNullableRecord(option, componentClass, fieldIndices);
                        case StructType nested -> storeRecord(nested, componentClass, fieldIndices);
                        default -> scalarSlots.get(fieldIndices.getFirst());
                    });
        }
        var owner = describe(recordClass);
        // Stack: record (uninitialised), record (uninitialised).
        code.new_(owner).dup();
        for (var index = 0; index < components.length; index++) {
            code.loadLocal(TypeKind.from(components[index].getType()).asLoadable(), componentSlots.get(index));
        }
        // Stack: record (uninitialised), record (uninitialised), components -> record.
        code.invokespecial(owner, ConstantDescs.INIT_NAME, JavaEmitter.canonicalConstructorDescriptor(recordClass));
    }

    /// Builds the record of the struct `type` from the scalars of `indices` into a new local, and returns its slot.
    private int storeRecord(StructType type, Class<?> recordClass, List<Integer> indices) {
        pushRecord(type, recordClass, indices);
        var slot = code.allocateLocal(TypeKind.REFERENCE);
        // Stack: record -> empty.
        code.astore(slot);
        return slot;
    }

    /// Builds the record of the `Option` `type` from the scalars of `indices` into a new local, and returns its
    /// slot: `null` for `None`, else the record of `Some`'s struct.
    private int storeNullableRecord(OptionType type, Class<?> recordClass, List<Integer> indices) {
        var slot = code.allocateLocal(TypeKind.REFERENCE);
        code.aconst_null().astore(slot);
        var none = code.newLabel();
        // Stack: tag, tag of Some.
        code.iload(scalarSlots.get(indices.getFirst())).loadConstant(BuiltinVariants.SOME_TAG);
        // Stack: empty.
        code.if_icmpne(none);
        pushRecord((StructType) type.valueType(), recordClass, someIndicesOf(type, indices));
        // Stack: record -> empty.
        code.astore(slot);
        code.labelBinding(none);
        return slot;
    }

    /// Reads the components of the record in local `recordSlot`, of `recordClass` and of the struct `type`, into
    /// the locals of the scalars of `indices`.
    private void readRecord(int recordSlot, StructType type, Class<?> recordClass, List<Integer> indices) {
        var fields = type.symbol().fields();
        var components = recordClass.getRecordComponents();
        var offset = 0;
        for (var fieldIndex = 0; fieldIndex < fields.size(); fieldIndex++) {
            var fieldType = fields.get(fieldIndex).type();
            var count = layouts.layoutOf(fieldType).scalarCount();
            var fieldIndices = indices.subList(offset, offset + count);
            offset += count;
            var component = components[fieldIndex];
            // Stack: record -> component.
            code.aload(recordSlot);
            invokeAccessor(component);
            switch (fieldType) {
                case OptionType option -> readNullableRecord(option, component.getType(), fieldIndices);
                case StructType nested -> {
                    checkReturned();
                    var nestedSlot = code.allocateLocal(TypeKind.REFERENCE);
                    // Stack: empty.
                    code.astore(nestedSlot);
                    readRecord(nestedSlot, nested, component.getType(), fieldIndices);
                }
                default -> {
                    if (isNonNullReference(fieldType)) {
                        checkReturned();
                    }
                    // Stack: empty.
                    code.storeLocal(kindOf(fieldType), scalarSlots.get(fieldIndices.getFirst()));
                }
            }
        }
    }

    /// Reads the record on the stack, which may be `null`, into the locals of the scalars of `indices`, those of
    /// the `Option` `type`: the tag of `None` and neutral values for `null`, else the tag of `Some` and the
    /// components of the record; the slots `Some` does not use get neutral values.
    private void readNullableRecord(OptionType type, Class<?> recordClass, List<Integer> indices) {
        var recordSlot = code.allocateLocal(TypeKind.REFERENCE);
        // Stack: empty.
        code.astore(recordSlot);
        var some = code.newLabel();
        var done = code.newLabel();
        code.aload(recordSlot).ifnonnull(some);
        var tagIndex = indices.getFirst();
        storeTag(tagIndex, BuiltinVariants.NONE_TAG);
        storeNeutralValues(indices.subList(1, indices.size()));
        code.goto_(done);
        code.labelBinding(some);
        storeTag(tagIndex, BuiltinVariants.SOME_TAG);
        var someIndices = someIndicesOf(type, indices);
        readRecord(recordSlot, (StructType) type.valueType(), recordClass, someIndices);
        var unused = new ArrayList<>(indices.subList(1, indices.size()));
        unused.removeAll(someIndices);
        storeNeutralValues(unused);
        code.labelBinding(done);
    }

    private void storeTag(int tagIndex, int tag) {
        // Stack: tag -> empty.
        code.loadConstant(tag).istore(scalarSlots.get(tagIndex));
    }

    /// Stores the neutral value of each scalar of `indices` in its local: `0`, `0.0` or `null`.
    private void storeNeutralValues(List<Integer> indices) {
        for (var index : indices) {
            var kind = kindOf(scalars.get(index).type());
            switch (kind) {
                case FLOAT -> code.fconst_0();
                case REFERENCE -> code.aconst_null();
                default -> code.iconst_0();
            }
            // Stack: value -> empty.
            code.storeLocal(kind, scalarSlots.get(index));
        }
    }

    /// Returns the layout indices of the scalars of `Some`'s struct among `indices`, those of the `Option` `type`.
    private List<Integer> someIndicesOf(OptionType type, List<Integer> indices) {
        var someIndices = new ArrayList<Integer>();
        for (var slot : layouts.fieldSlots(type, BuiltinVariants.SOME_TAG, 0)) {
            someIndices.add(indices.get(slot));
        }
        return someIndices;
    }

    private void invokeAccessor(RecordComponent component) {
        var owner = describe(component.getDeclaringRecord());
        code.invokevirtual(owner, component.getName(), MethodTypeDesc.of(describe(component.getType())));
    }

    /// Checks the value on top of the stack, a component declared non-null, for `null`.
    private void checkReturned() {
        // Stack: value, value -> value.
        code.dup();
        RuntimeReferences.invokeStatic(code, CompilerRuntime.JAVA_BOUNDARY_CHECK_RETURNED);
    }

    private List<Integer> allScalars() {
        var indices = new ArrayList<Integer>();
        for (var index = 0; index < scalars.size(); index++) {
            indices.add(index);
        }
        return indices;
    }

    private String constantNameOf(Scalar scalar) {
        return constantPrefix + scalar.path();
    }

    private static boolean isNonNullReference(Type type) {
        return type == BuiltinType.STRING || type instanceof JavaClassType;
    }

    private static TypeKind kindOf(Type type) {
        return JvmTypes.typeKindOf(type).asLoadable();
    }

    private static ClassDesc describe(Class<?> type) {
        return type.describeConstable().orElseThrow();
    }
}
