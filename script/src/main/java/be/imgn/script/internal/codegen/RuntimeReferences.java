package be.imgn.script.internal.codegen;

import be.imgn.script.internal.runtime.CompilerRuntime;
import be.imgn.script.internal.runtime.CompilerRuntime.RuntimeMember;
import java.lang.classfile.CodeBuilder;
import java.lang.constant.DirectMethodHandleDesc;
import java.lang.constant.DynamicConstantDesc;
import java.lang.constant.MethodHandleDesc;

/// Emits references to the compiler runtime, always through the members [CompilerRuntime] lists, so that generated
/// code cannot reference anything else by accident.
final class RuntimeReferences {

    /// The index of the VM services object in every linkage table (DESIGN.md 5.2).
    private static final int VM_SERVICES_LINKAGE_INDEX = 0;

    private static final DynamicConstantDesc<Object> VM_SERVICES_CONSTANT = DynamicConstantDesc.ofNamed(
            MethodHandleDesc.ofMethod(
                    DirectMethodHandleDesc.Kind.STATIC,
                    CompilerRuntime.LINKAGE_ENTRY.owner(),
                    CompilerRuntime.LINKAGE_ENTRY.name(),
                    CompilerRuntime.LINKAGE_ENTRY.type()),
            "vmServices",
            CompilerRuntime.VM_SERVICES,
            VM_SERVICES_LINKAGE_INDEX);

    private RuntimeReferences() {}

    /// Pushes the VM's services object. It is a dynamic constant, so after the first execution the JIT treats it as a
    /// constant.
    static void loadVmServices(CodeBuilder code) {
        code.ldc(VM_SERVICES_CONSTANT);
    }

    static void invokeStatic(CodeBuilder code, RuntimeMember member) {
        requireKind(member, CompilerRuntime.MemberKind.STATIC_METHOD);
        code.invokestatic(member.owner(), member.name(), member.type());
    }

    static void invokeVirtual(CodeBuilder code, RuntimeMember member) {
        requireKind(member, CompilerRuntime.MemberKind.INSTANCE_METHOD);
        code.invokevirtual(member.owner(), member.name(), member.type());
    }

    private static void requireKind(RuntimeMember member, CompilerRuntime.MemberKind expectedKind) {
        if (member.kind() != expectedKind) {
            throw new IllegalArgumentException(member + " is not a " + expectedKind);
        }
    }
}
