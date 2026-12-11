package be.imgn.script.internal.codegen;

import be.imgn.script.internal.java.JavaClasses;
import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.layout.Scalar;
import be.imgn.script.internal.semantics.StructType;
import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeBuilder;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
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
/// The record code is [RecordTransfers]'. No call is covered by a handler: the bridges run no script code, so an
/// exception of a record's constructor or accessor propagates to the host unchanged (design 10.3). A `null` non-null
/// component traps with `java returned null`, as it does when the record crosses into a script.
public final class GlobalBridgeEmitter {

    /// The name of the method that reads the variable.
    public static final String GETTER_NAME = "get$host";

    /// The name of the method that writes the variable.
    public static final String SETTER_NAME = "set$host";

    private static final int PUBLIC_STATIC = ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC;

    private final CodeBuilder code;
    private final RecordTransfers records;
    private final List<Scalar> scalars;
    private final String path;

    private GlobalBridgeEmitter(CodeBuilder code, Layouts layouts, StructType type, String path) {
        this.code = code;
        this.records = new RecordTransfers(code, layouts, type);
        this.scalars = records.scalars();
        this.path = path;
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
            var slot = code.allocateLocal(RecordTransfers.kindOf(scalar.type()));
            // Stack: empty.
            code.storeLocal(RecordTransfers.kindOf(scalar.type()), slot);
            records.addLocal(slot);
        }
        records.pushRecord(type, recordClass);
        // Stack: record -> empty.
        code.areturn();
    }

    /// Emits `set$host`: every component of the record, its parameter, read into the locals of its scalars, then
    /// every cell written.
    private void emitSetter(StructType type, Class<?> recordClass) {
        records.allocateLocals();
        records.readRecord(code.parameterSlot(0), type, recordClass);
        for (var index = 0; index < scalars.size(); index++) {
            var scalar = scalars.get(index);
            var cell = VariableEmitter.cellClassOf(scalar.type());
            // Stack: cell.
            RuntimeReferences.loadLinkageEntry(code, index, constantNameOf(scalar), cell.type());
            // Stack: cell, value.
            code.loadLocal(RecordTransfers.kindOf(scalar.type()), records.localOf(index));
            // Stack: empty.
            RuntimeReferences.invokeVirtual(code, cell.set());
        }
        code.return_();
    }

    private String constantNameOf(Scalar scalar) {
        return VariableEmitter.constantNameOf(path, scalar.path());
    }

    private static ClassDesc describe(Class<?> type) {
        return type.describeConstable().orElseThrow();
    }
}
