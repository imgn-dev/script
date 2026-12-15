package be.imgn.script.internal.codegen;

import be.imgn.script.internal.java.JavaClasses;
import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.runtime.CompilerRuntime;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.FunctionType;
import be.imgn.script.internal.semantics.StructType;
import be.imgn.script.internal.vm.EventSignature;
import java.lang.classfile.ClassBuilder;
import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.TypeKind;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.util.ArrayList;
import java.util.List;

/// Generates the class of an engine's event bridge unit (milestone 6 design 9.5): a public final class with no
/// fields, no constructor and no linkage entry, compiled once per engine, with public static methods for each
/// event the engine declares, by its index `i` in declaration order:
///
/// - `dispatch$i(EventRegistry, S...)V`, the dispatcher, whose parameters after the registry are the scalars of
///   the event's parameters: a loop over the registry's snapshot that skips cancelled entries, records the pin
///   stack's depth and protects the entry's value, calls the value's target with `invokeExact`, applies the
///   trap policy to a `ScriptTrap` it throws, and unwinds to the recorded depth; then throws the first trap if
///   the policy kept one. The loop's one handler catches `ScriptTrap` only: the per-trap work is the
///   registry's.
/// - for an event with record parameters, `raise$i(EventRegistry, P...)V`, its host-facing method, which reads
///   the components of every record argument into locals, accessors first, then calls the dispatcher: no
///   handler runs once a record's code has, and an accessor's exception reaches the caller unchanged.
///
/// The unit's frames are not script frames: a raise has no frame of its own (design 8).
public final class EventBridgeEmitter {

    /// The prefix of the name of an event's dispatcher, its index following.
    public static final String DISPATCH_PREFIX = "dispatch$";

    /// The prefix of the name of an event's host-facing method, its index following.
    public static final String RAISE_PREFIX = "raise$";

    private static final int PUBLIC_STATIC = ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC;

    /// The local of the registry in every method.
    private static final int REGISTRY_SLOT = 0;

    private final CodeBuilder code;
    private final Layouts layouts;

    private EventBridgeEmitter(CodeBuilder code, Layouts layouts) {
        this.code = code;
        this.layouts = layouts;
    }

    /// Returns the class `className` of the event bridge unit of an engine that declares `events`, in
    /// declaration order, and `javaClasses`.
    public static byte[] emit(String className, List<EventSignature> events, JavaClasses javaClasses) {
        var layouts = new Layouts();
        return ModuleClassEmitter.build(className, "the event bridge unit", javaClasses, classBuilder -> {
            classBuilder
                    .withVersion(ClassFile.JAVA_25_VERSION, 0)
                    .withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL | ClassFile.ACC_SUPER);
            for (var index = 0; index < events.size(); index++) {
                addMethods(classBuilder, className, layouts, index, events.get(index));
            }
        });
    }

    private static void addMethods(
            ClassBuilder classBuilder, String className, Layouts layouts, int index, EventSignature event) {
        var valueCall = valueCallTypeOf(event);
        classBuilder.withMethodBody(
                DISPATCH_PREFIX + index,
                dispatchTypeOf(event),
                PUBLIC_STATIC,
                code -> new EventBridgeEmitter(code, layouts).emitDispatch(valueCall));
        if (hasRecords(event)) {
            classBuilder.withMethodBody(
                    RAISE_PREFIX + index,
                    raiseTypeOf(event),
                    PUBLIC_STATIC,
                    code -> new EventBridgeEmitter(code, layouts).emitRaise(ClassDesc.of(className), index, event));
        }
    }

    /// Returns whether the event takes a record, which its host-facing method reads.
    public static boolean hasRecords(EventSignature event) {
        return event.parameterTypes().stream().anyMatch(type -> type instanceof StructType);
    }

    /// Returns the type of `MethodHandle.invokeExact` in the dispatcher's call of a handler of `event`,
    /// `(FunctionValue, S...)V`: a call through a value of the function type `fn(P...)`.
    public static MethodTypeDesc valueCallTypeOf(EventSignature event) {
        return new MethodDescriptors(new Layouts())
                .ofValueCall(new FunctionType(event.parameterTypes(), BuiltinType.UNIT));
    }

    /// Returns the type of the dispatcher of `event`, `(EventRegistry, S...)V`.
    public static MethodTypeDesc dispatchTypeOf(EventSignature event) {
        var parameters = new ArrayList<ClassDesc>(valueCallTypeOf(event).parameterList());
        parameters.set(0, CompilerRuntime.EVENT_REGISTRY);
        return MethodTypeDesc.of(ConstantDescs.CD_void, parameters);
    }

    /// Returns the type of the host-facing method of `event`, `(EventRegistry, P...)V`, `P` the Java types of a
    /// raise.
    public static MethodTypeDesc raiseTypeOf(EventSignature event) {
        var parameters = new ArrayList<ClassDesc>();
        parameters.add(CompilerRuntime.EVENT_REGISTRY);
        for (var parameterClass : event.methodType().parameterList()) {
            parameters.add(RecordTransfers.describe(parameterClass));
        }
        return MethodTypeDesc.of(ConstantDescs.CD_void, parameters);
    }

    /// Emits the dispatcher, whose call of a handler is through a value of type `valueCall`.
    private void emitDispatch(MethodTypeDesc valueCall) {
        var snapshot = code.allocateLocal(TypeKind.REFERENCE);
        var first = code.allocateLocal(TypeKind.REFERENCE);
        var index = code.allocateLocal(TypeKind.INT);
        var value = code.allocateLocal(TypeKind.REFERENCE);
        var depth = code.allocateLocal(TypeKind.INT);
        var loop = code.newLabel();
        var next = code.newLabel();
        var end = code.newLabel();
        var callStart = code.newLabel();
        var callEnd = code.newLabel();
        var handler = code.newLabel();
        var leave = code.newLabel();
        // Locals: the snapshot, read once; no trap yet; the first entry.
        code.aload(REGISTRY_SLOT);
        RuntimeReferences.invokeVirtual(code, CompilerRuntime.EVENT_REGISTRY_SNAPSHOT);
        code.astore(snapshot).aconst_null().astore(first).iconst_0().istore(index);
        code.labelBinding(loop);
        // Stack: index, size -> empty: the loop ends after the last entry.
        code.iload(index).aload(snapshot);
        RuntimeReferences.invokeStatic(code, CompilerRuntime.EVENT_REGISTRY_SIZE);
        code.if_icmpge(end);
        // Stack: snapshot, index -> value, null for a cancelled entry, which is skipped.
        code.aload(snapshot).iload(index);
        RuntimeReferences.invokeStatic(code, CompilerRuntime.EVENT_REGISTRY_ACTIVE_VALUE);
        code.astore(value).aload(value).ifnull(next);
        // Stack: registry, value -> depth: the value protected.
        code.aload(REGISTRY_SLOT).aload(value);
        RuntimeReferences.invokeVirtual(code, CompilerRuntime.EVENT_REGISTRY_ENTER);
        code.istore(depth);
        code.labelBinding(callStart);
        // Stack: target, value, scalars -> empty: the call through the value.
        code.aload(value);
        RuntimeReferences.invokeVirtual(code, CompilerRuntime.FUNCTION_VALUE_TARGET);
        code.aload(value);
        for (var scalar = 1; scalar < valueCall.parameterCount(); scalar++) {
            code.loadLocal(TypeKind.from(valueCall.parameterType(scalar)), code.parameterSlot(scalar));
        }
        RuntimeReferences.invokeFunctionValue(code, valueCall);
        code.labelBinding(callEnd);
        code.goto_(leave);
        code.labelBinding(handler);
        // Stack: trap -> empty: the policy applied, the first trap kept.
        var trap = code.allocateLocal(TypeKind.REFERENCE);
        code.astore(trap).aload(REGISTRY_SLOT).aload(trap).iload(depth).aload(first);
        RuntimeReferences.invokeVirtual(code, CompilerRuntime.EVENT_REGISTRY_TRAPPED);
        code.astore(first);
        code.labelBinding(leave);
        code.aload(REGISTRY_SLOT).iload(depth);
        RuntimeReferences.invokeVirtual(code, CompilerRuntime.EVENT_REGISTRY_LEAVE);
        code.labelBinding(next);
        code.iinc(index, 1).goto_(loop);
        code.labelBinding(end);
        code.aload(REGISTRY_SLOT).aload(first);
        RuntimeReferences.invokeVirtual(code, CompilerRuntime.EVENT_REGISTRY_FINISH);
        code.return_();
        code.exceptionCatch(callStart, callEnd, handler, CompilerRuntime.SCRIPT_TRAP);
    }

    /// Emits the host-facing method of `event`, of index `index`, in the class `owner`: every record argument's
    /// components read into locals, then the dispatcher called with the registry and every scalar.
    private void emitRaise(ClassDesc owner, int index, EventSignature event) {
        var parameterClasses = event.methodType().parameterList();
        var records = new ArrayList<RecordTransfers>();
        for (var parameter = 0; parameter < parameterClasses.size(); parameter++) {
            if (event.parameterTypes().get(parameter) instanceof StructType struct) {
                var transfers = new RecordTransfers(code, layouts, struct);
                transfers.allocateLocals();
                transfers.readRecord(code.parameterSlot(parameter + 1), struct, parameterClasses.get(parameter));
                records.add(transfers);
            } else {
                records.add(null);
            }
        }
        code.aload(REGISTRY_SLOT);
        for (var parameter = 0; parameter < parameterClasses.size(); parameter++) {
            var transfers = records.get(parameter);
            if (transfers == null) {
                code.loadLocal(
                        TypeKind.from(parameterClasses.get(parameter)).asLoadable(), code.parameterSlot(parameter + 1));
                continue;
            }
            for (var scalar = 0; scalar < transfers.scalars().size(); scalar++) {
                var scalarType = transfers.scalars().get(scalar).type();
                code.loadLocal(RecordTransfers.kindOf(scalarType), transfers.localOf(scalar));
            }
        }
        code.invokestatic(owner, DISPATCH_PREFIX + index, dispatchTypeOf(event));
        code.return_();
    }
}
