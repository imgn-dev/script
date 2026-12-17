package be.imgn.script.internal.codegen;

import be.imgn.script.internal.java.JavaClasses;
import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.layout.ScalarKind;
import be.imgn.script.internal.runtime.CompilerRuntime;
import be.imgn.script.internal.semantics.FunctionType;
import be.imgn.script.internal.semantics.StructType;
import be.imgn.script.internal.semantics.Type;
import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.TypeKind;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.EnumMap;

/// Generates the class of an engine's adapter unit (milestone 6 design 5.2): a public final class with no fields and
/// no constructor, and no linkage entry, whose one public static method [#ADAPTER_METHOD_NAME] lets Java call a
/// function value through a host functional interface. The method of the interface `(P...)R`, whose types map
/// exactly to the function type `fn(T...) -> U` (design 5.1), gives the adapter the type
/// `(FunctionValue, ReturnRegisters, P...)R`:
///
/// - each record argument has its components read into locals, accessors first, so that no record code runs once
///   the call has begun ([RecordTransfers]);
/// - then the call through the value, `invokeExact` of its target with the scalars of the arguments, as generated
///   code makes it;
/// - then a struct result's record is built from the call's result and the return registers, whose references
///   are taken, which clears them.
///
/// No call is covered by a handler: an exception of a record's accessor or constructor reaches the Java caller
/// unchanged, and the unit's frames are not script frames, so a trap of its own names no module. The VM's runtime
/// binds the registers and wraps the adapter as a host entry (`JavaAdapter`).
public final class AdapterEmitter {

    /// The name of the adapter's method.
    public static final String ADAPTER_METHOD_NAME = "adapt";

    private static final int PUBLIC_STATIC = ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC;

    /// The local of the function value called.
    private static final int VALUE_SLOT = 0;

    /// The local of the VM's return registers.
    private static final int REGISTERS_SLOT = 1;

    private final CodeBuilder code;
    private final Layouts layouts;
    private final Method method;
    private final FunctionType type;

    private AdapterEmitter(CodeBuilder code, Layouts layouts, Method method, FunctionType type) {
        this.code = code;
        this.layouts = layouts;
        this.method = method;
        this.type = type;
    }

    /// Returns the class `className` of the adapter unit of the host functional interface whose method is
    /// `method`, which maps to the function type `type`, on an engine declaring `javaClasses`.
    public static byte[] emit(String className, Method method, FunctionType type, JavaClasses javaClasses) {
        var layouts = new Layouts();
        return ModuleClassEmitter.build(
                className,
                "the adapter of " + method.getDeclaringClass().getName(),
                javaClasses,
                classBuilder -> classBuilder
                        .withVersion(ClassFile.JAVA_25_VERSION, 0)
                        .withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL | ClassFile.ACC_SUPER)
                        .withMethodBody(
                                ADAPTER_METHOD_NAME,
                                adapterTypeOf(method),
                                PUBLIC_STATIC,
                                code -> new AdapterEmitter(code, layouts, method, type).emitAdapter()));
    }

    /// Returns the type of `MethodHandle.invokeExact` in a call through a value of `type`, `(FunctionValue,
    /// P...)R`, which an adapter of the type makes.
    public static MethodTypeDesc valueCallTypeOf(FunctionType type) {
        return new MethodDescriptors(new Layouts()).ofValueCall(type);
    }

    /// Returns the type of the adapter of the interface method `method`: `(FunctionValue, ReturnRegisters, P...)R`.
    private static MethodTypeDesc adapterTypeOf(Method method) {
        var parameters = new ArrayList<ClassDesc>();
        parameters.add(CompilerRuntime.FUNCTION_VALUE);
        parameters.add(CompilerRuntime.RETURN_REGISTERS);
        for (var parameterClass : method.getParameterTypes()) {
            parameters.add(RecordTransfers.describe(parameterClass));
        }
        return MethodTypeDesc.of(RecordTransfers.describe(method.getReturnType()), parameters);
    }

    private void emitAdapter() {
        var parameterClasses = method.getParameterTypes();
        // The components of each record argument, read before the call: by parameter, its transfers or null.
        var records = new ArrayList<RecordTransfers>();
        for (var index = 0; index < parameterClasses.length; index++) {
            if (type.parameterTypes().get(index) instanceof StructType struct) {
                var transfers = new RecordTransfers(code, layouts, struct);
                transfers.allocateLocals();
                transfers.readRecord(parameterSlot(index), struct, parameterClasses[index]);
                records.add(transfers);
            } else {
                records.add(null);
            }
        }
        // Stack: value, value -> value, target -> target, value.
        code.aload(VALUE_SLOT).dup();
        RuntimeReferences.invokeVirtual(code, CompilerRuntime.FUNCTION_VALUE_TARGET);
        code.swap();
        for (var index = 0; index < parameterClasses.length; index++) {
            var transfers = records.get(index);
            if (transfers == null) {
                code.loadLocal(TypeKind.from(parameterClasses[index]).asLoadable(), parameterSlot(index));
                continue;
            }
            for (var scalar = 0; scalar < transfers.scalars().size(); scalar++) {
                var scalarType = transfers.scalars().get(scalar).type();
                code.loadLocal(RecordTransfers.kindOf(scalarType), transfers.localOf(scalar));
            }
        }
        // Stack: target, value, scalars -> result's first scalar, if any.
        RuntimeReferences.invokeFunctionValue(code, valueCallTypeOf(type));
        var resultType = type.resultType();
        if (resultType instanceof StructType struct) {
            returnRecord(struct, method.getReturnType());
        } else {
            code.return_(TypeKind.from(method.getReturnType()).asLoadable());
        }
    }

    /// Builds and returns the record of `recordClass` of the struct `type` the call returned: its first scalar on
    /// the stack, the others in the return registers.
    private void returnRecord(StructType type, Class<?> recordClass) {
        var transfers = new RecordTransfers(code, layouts, type);
        var scalars = transfers.scalars();
        var registers = new EnumMap<ScalarKind, Integer>(ScalarKind.class);
        for (var index = 0; index < scalars.size(); index++) {
            var scalar = scalars.get(index);
            var kind = RecordTransfers.kindOf(scalar.type());
            if (index > 0) {
                var register = registers.getOrDefault(scalar.kind(), 0);
                registers.put(scalar.kind(), register + 1);
                // Stack: registers, index -> value.
                code.aload(REGISTERS_SLOT).loadConstant(register);
                readRegister(scalar.kind(), scalar.type());
            }
            var slot = code.allocateLocal(kind);
            // Stack: value -> empty.
            code.storeLocal(kind, slot);
            transfers.addLocal(slot);
        }
        transfers.pushRecord(type, recordClass);
        // Stack: record -> empty.
        code.areturn();
    }

    /// Reads the register of kind `kind` whose index is on the stack: a reference is taken, which clears its
    /// register, and cast to the class of `type`.
    private void readRegister(ScalarKind kind, Type type) {
        var reader = switch (kind) {
            case INT -> CompilerRuntime.RETURN_REGISTERS_GET_INT;
            case FLOAT -> CompilerRuntime.RETURN_REGISTERS_GET_FLOAT;
            case LONG -> CompilerRuntime.RETURN_REGISTERS_GET_LONG;
            case REFERENCE -> CompilerRuntime.RETURN_REGISTERS_TAKE_REFERENCE;
        };
        RuntimeReferences.invokeVirtual(code, reader);
        var valueClass = JvmTypes.descriptorOf(type);
        if (kind == ScalarKind.REFERENCE && !valueClass.equals(ConstantDescs.CD_Object)) {
            // Stack: value, as an Object -> value, of its class.
            code.checkcast(valueClass);
        }
    }

    /// Returns the local of the interface method's parameter `index`, after the value and the registers.
    private int parameterSlot(int index) {
        return code.parameterSlot(index + 2);
    }
}
