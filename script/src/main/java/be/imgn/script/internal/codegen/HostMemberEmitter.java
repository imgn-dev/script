package be.imgn.script.internal.codegen;

import be.imgn.script.internal.java.HostLookups;
import be.imgn.script.internal.java.JavaField;
import be.imgn.script.internal.java.JavaMethod;
import be.imgn.script.internal.runtime.CompilerRuntime;
import java.lang.classfile.CodeBuilder;
import java.lang.constant.ConstantDescs;
import java.lang.constant.DirectMethodHandleDesc;
import java.lang.constant.DynamicCallSiteDesc;
import java.lang.constant.MethodHandleDesc;
import java.lang.invoke.MethodHandleInfo;
import java.lang.invoke.MethodType;
import java.lang.reflect.RecordComponent;

/// Emits the `invokedynamic` of a host member ([HostLookups]): a member of a type the host opened through a lookup,
/// or of a class whose descriptor names one, a record's canonical constructor or accessor, an enum constant or a
/// type test. Its bootstrap, `Linkage.hostMember`, takes the member's reference kind, its owner's binary name, its
/// name and its descriptor; its type is the handle's, each class replaced by its carrier, so that no instruction
/// names a class generated code cannot access. It stands in the call site's method ([LinkSites#invoke]).
final class HostMemberEmitter {

    private static final DirectMethodHandleDesc BOOTSTRAP = MethodHandleDesc.ofMethod(
            DirectMethodHandleDesc.Kind.STATIC,
            CompilerRuntime.LINKAGE_HOST_MEMBER.owner(),
            CompilerRuntime.LINKAGE_HOST_MEMBER.name(),
            CompilerRuntime.LINKAGE_HOST_MEMBER.type());

    private static final MethodType TYPE_TEST = MethodType.methodType(boolean.class, Object.class);

    private HostMemberEmitter() {}

    /// Emits the invocation of `method`, with its receiver and arguments on the stack: the object for a
    /// constructor, which takes no `new` before.
    static void invoke(CodeBuilder code, JavaMethod method) {
        emit(
                code,
                HostLookups.kindOf(method),
                method.declaringClass().javaClass(),
                method.name(),
                HostLookups.memberTypeOf(method));
    }

    /// Emits the read of `field`, or its write if `write`, with its receiver, if any, and the value written on the
    /// stack.
    static void access(CodeBuilder code, JavaField field, boolean write) {
        emit(
                code,
                HostLookups.kindOf(field, write),
                field.declaringClass().javaClass(),
                field.name(),
                MethodType.methodType(field.type().javaClass()));
    }

    /// Emits the construction of a record of `recordClass` from its components on the stack.
    static void construct(CodeBuilder code, Class<?> recordClass) {
        emit(
                code,
                MethodHandleInfo.REF_newInvokeSpecial,
                recordClass,
                ConstantDescs.INIT_NAME,
                HostLookups.canonicalConstructorType(recordClass));
    }

    /// Emits the call of the accessor of `component`, with the record on the stack.
    static void readComponent(CodeBuilder code, RecordComponent component) {
        emit(
                code,
                MethodHandleInfo.REF_invokeVirtual,
                component.getDeclaringRecord(),
                component.getName(),
                MethodType.methodType(component.getType()));
    }

    /// Emits a type test of `type`, with the value tested on the stack: `1` if it is an instance, else `0`.
    static void testType(CodeBuilder code, Class<?> type) {
        emit(code, HostLookups.TYPE_TEST, type, "isInstance", TYPE_TEST);
    }

    /// Emits the read of the static field `name` of type `fieldType` declared by `owner`: an enum constant.
    static void readStatic(CodeBuilder code, Class<?> owner, String name, Class<?> fieldType) {
        emit(code, MethodHandleInfo.REF_getStatic, owner, name, MethodType.methodType(fieldType));
    }

    private static void emit(CodeBuilder code, int kind, Class<?> owner, String name, MethodType memberType) {
        var isField = kind >= MethodHandleInfo.REF_getField && kind <= MethodHandleInfo.REF_putStatic;
        var descriptor = isField ? memberType.returnType().descriptorString() : memberType.toMethodDescriptorString();
        var type = HostLookups.carrierType(HostLookups.handleType(kind, owner, memberType))
                .describeConstable()
                .orElseThrow();
        var callName = kind == MethodHandleInfo.REF_newInvokeSpecial ? "new" : name;
        LinkSites.invoke(
                code, DynamicCallSiteDesc.of(BOOTSTRAP, callName, type, kind, owner.getName(), name, descriptor));
    }
}
