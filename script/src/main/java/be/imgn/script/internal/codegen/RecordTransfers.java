package be.imgn.script.internal.codegen;

import be.imgn.script.internal.java.HostLookups;
import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.layout.Scalar;
import be.imgn.script.internal.runtime.CompilerRuntime;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.BuiltinVariants;
import be.imgn.script.internal.semantics.JavaClassType;
import be.imgn.script.internal.semantics.OptionType;
import be.imgn.script.internal.semantics.StructType;
import be.imgn.script.internal.semantics.Type;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.TypeKind;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.List;

/// The transfers between a record that crosses the boundary with Java and the scalars of its struct's layout, each
/// in a local of the method being emitted (milestone 4 design 8.3): the code of the bridges of global variables
/// ([GlobalBridgeEmitter]) and of the adapters through which Java calls a function value ([AdapterEmitter]).
///
/// A record is built from its scalars nested records first, each into a local of its own, so that no record's
/// code runs between two reads of the scalars; a nullable nested record is `null` when the tag of its `Option` is
/// that of `None`. A record is read by calling every accessor, recursively, into the locals, checking each non-null
/// reference component for `null` as any record from Java is (`java returned null`); a `null` nullable nested record
/// gives the tag of `None` and neutral values in the other slots of its `Option`. No call is covered by a handler:
/// an exception of a record's constructor or accessor propagates unchanged. A record the host opened through a lookup,
/// or one with a component of such a type, is built and read through the handles of its members ([HostMemberEmitter]).
final class RecordTransfers {

    private final CodeBuilder code;
    private final Layouts layouts;
    private final List<Scalar> scalars;

    /// The local slot of each scalar, by its index in the layout.
    private final List<Integer> scalarSlots = new ArrayList<>();

    /// Creates the transfers of the struct `type` in the method of `code`, with no local yet.
    RecordTransfers(CodeBuilder code, Layouts layouts, StructType type) {
        this.code = code;
        this.layouts = layouts;
        this.scalars = layouts.layoutOf(type).scalars();
    }

    /// Returns the scalars of the struct's layout, in layout order.
    List<Scalar> scalars() {
        return scalars;
    }

    /// Records `slot` as the local of the next scalar, in layout order.
    void addLocal(int slot) {
        scalarSlots.add(slot);
    }

    /// Allocates a local for each scalar of the layout.
    void allocateLocals() {
        for (var scalar : scalars) {
            scalarSlots.add(code.allocateLocal(kindOf(scalar.type())));
        }
    }

    /// Returns the local of the scalar of layout index `index`.
    int localOf(int index) {
        return scalarSlots.get(index);
    }

    /// Pushes the record of `recordClass` of the struct `type`, the struct of these transfers, from the locals.
    void pushRecord(StructType type, Class<?> recordClass) {
        pushRecordFrom(type, recordClass, allScalars());
    }

    /// Reads the components of the record in local `recordSlot`, of `recordClass` and of the struct `type`, the
    /// struct of these transfers, into the locals.
    void readRecord(int recordSlot, StructType type, Class<?> recordClass) {
        readRecordInto(recordSlot, type, recordClass, allScalars());
    }

    /// Pushes the record of `recordClass` of the struct `type` whose scalars are those of the layout indices
    /// `indices`: each nested record is built first into a local, then the record's constructor takes its
    /// components from the locals.
    private void pushRecordFrom(StructType type, Class<?> recordClass, List<Integer> indices) {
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
        if (HostLookups.isHostRecord(recordClass)) {
            loadComponents(components, componentSlots);
            // Stack: components -> record.
            HostMemberEmitter.construct(code, recordClass);
            return;
        }
        var owner = describe(recordClass);
        // Stack: record (uninitialised), record (uninitialised).
        code.new_(owner).dup();
        loadComponents(components, componentSlots);
        // Stack: record (uninitialised), record (uninitialised), components -> record.
        code.invokespecial(owner, ConstantDescs.INIT_NAME, JavaEmitter.canonicalConstructorDescriptor(recordClass));
    }

    private void loadComponents(RecordComponent[] components, List<Integer> componentSlots) {
        for (var index = 0; index < components.length; index++) {
            code.loadLocal(TypeKind.from(components[index].getType()).asLoadable(), componentSlots.get(index));
        }
    }

    /// Builds the record of the struct `type` from the scalars of `indices` into a new local, and returns its slot.
    private int storeRecord(StructType type, Class<?> recordClass, List<Integer> indices) {
        pushRecordFrom(type, recordClass, indices);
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
        pushRecordFrom((StructType) type.valueType(), recordClass, someIndicesOf(type, indices));
        // Stack: record -> empty.
        code.astore(slot);
        code.labelBinding(none);
        return slot;
    }

    /// Reads the components of the record in local `recordSlot`, of `recordClass` and of the struct `type`, into
    /// the locals of the scalars of `indices`.
    private void readRecordInto(int recordSlot, StructType type, Class<?> recordClass, List<Integer> indices) {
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
                    readRecordInto(nestedSlot, nested, component.getType(), fieldIndices);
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
        readRecordInto(recordSlot, (StructType) type.valueType(), recordClass, someIndices);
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
                case LONG -> code.lconst_0();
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
        if (HostLookups.isHostRecord(component.getDeclaringRecord())) {
            HostMemberEmitter.readComponent(code, component);
            return;
        }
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

    private static boolean isNonNullReference(Type type) {
        return type == BuiltinType.STRING || type instanceof JavaClassType;
    }

    /// Returns the kind of the local of a scalar of type `type`.
    static TypeKind kindOf(Type type) {
        return JvmTypes.typeKindOf(type).asLoadable();
    }

    /// Returns the descriptor of `type` in the signature of a generated method: its carrier
    /// ([HostLookups#carrierOf(Class)]).
    static ClassDesc describe(Class<?> type) {
        return HostLookups.carrierOf(type).describeConstable().orElseThrow();
    }
}
