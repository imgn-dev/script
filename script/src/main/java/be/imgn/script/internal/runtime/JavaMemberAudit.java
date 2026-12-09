package be.imgn.script.internal.runtime;

import be.imgn.script.internal.java.JavaClasses;
import be.imgn.script.internal.java.JavaField;
import be.imgn.script.internal.java.JavaMember;
import be.imgn.script.internal.java.JavaMethod;
import java.lang.classfile.Opcode;
import java.lang.classfile.constantpool.FieldRefEntry;
import java.lang.classfile.constantpool.InterfaceMethodRefEntry;
import java.lang.classfile.constantpool.MemberRefEntry;
import java.lang.classfile.instruction.ExceptionCatch;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.NewObjectInstruction;
import java.lang.constant.ClassDesc;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// The member-level part of the sandbox audit for the classes an engine declares (milestone 3 design 9.2): a field
/// or method reference whose owner is a declared class must name a member that class declares and that is visible,
/// with its exact name and descriptor, and must be used the right way: `invokestatic` for a static method (with the
/// interface flag if its owner is an interface), `invokeinterface` for an instance method of an interface,
/// `invokevirtual` for one of a class, `invokespecial` for a constructor only, `getstatic`/`putstatic` for a static
/// field and `getfield`/`putfield` for an instance field, `put*` only for a writable one. `new` may only create an
/// object of a declared class with a visible constructor, and every exception handler catches
/// `java/lang/Exception`, the only type generated code catches.
///
/// A constructor is checked by owner and descriptor (plan amendment 12): the verifier already ties its
/// `invokespecial` to an object of that class created by `new`.
final class JavaMemberAudit {

    private final Map<MemberKey, JavaMember> visibleMembers = new HashMap<>();
    private final Set<ClassDesc> constructibleClasses = new HashSet<>();
    private final List<String> violations;

    /// Prepares the audit of references to the members of `javaClasses`, reporting into `violations`.
    JavaMemberAudit(JavaClasses javaClasses, List<String> violations) {
        this.violations = violations;
        for (var declaredClass : javaClasses.declaredClasses()) {
            var model = javaClasses.model(declaredClass);
            model.constructors().forEach(this::add);
            model.methods().values().forEach(overloads -> overloads.forEach(this::add));
            model.fields().values().forEach(this::add);
            if (!model.constructors().isEmpty()) {
                constructibleClasses.add(describe(declaredClass.javaClass()));
            }
        }
    }

    /// Returns whether `reference`, a field or method reference whose owner is not the audited class, names a
    /// visible member of a declared class: a method reference of a class, an interface method reference of an
    /// interface, or a field reference.
    boolean isVisibleMember(MemberRefEntry reference) {
        return find(reference) != null;
    }

    /// Checks that a visible member is invoked the right way; other invocations are not Java members.
    void auditInvoke(InvokeInstruction invoke) {
        var member = find(invoke.method());
        if (!(member instanceof JavaMethod method)) {
            return;
        }
        var expected = switch (method.kind()) {
            case CONSTRUCTOR -> Opcode.INVOKESPECIAL;
            case STATIC_METHOD -> Opcode.INVOKESTATIC;
            case INSTANCE_METHOD -> method.ownerIsInterface() ? Opcode.INVOKEINTERFACE : Opcode.INVOKEVIRTUAL;
        };
        if (invoke.opcode() != expected || invoke.isInterface() != method.ownerIsInterface()) {
            violations.add("Java member invoked the wrong way (" + invoke.opcode() + "): " + describe(invoke.method()));
        }
    }

    /// Checks that a visible field is accessed the right way, and written only if it is writable.
    void auditFieldInstruction(FieldInstruction instruction) {
        var member = find(instruction.field());
        if (!(member instanceof JavaField field)) {
            return;
        }
        var opcode = instruction.opcode();
        var isStaticInstruction = opcode == Opcode.GETSTATIC || opcode == Opcode.PUTSTATIC;
        var isWrite = opcode == Opcode.PUTSTATIC || opcode == Opcode.PUTFIELD;
        if (isStaticInstruction != field.isStatic()) {
            violations.add("Java field accessed the wrong way (" + opcode + "): " + describe(instruction.field()));
        } else if (isWrite && !field.writable()) {
            violations.add("Java field not writable: " + describe(instruction.field()));
        }
    }

    /// Checks that `new` creates an object of a declared class with a visible constructor.
    void auditNew(NewObjectInstruction instruction) {
        var type = instruction.className().asSymbol();
        if (!constructibleClasses.contains(type)) {
            violations.add("new of a class scripts cannot construct: " + type.descriptorString());
        }
    }

    /// Checks that an exception handler catches `java/lang/Exception`.
    void auditCatch(ExceptionCatch handler) {
        var catchType = handler.catchType();
        if (catchType.isEmpty() || !catchType.get().asSymbol().equals(CompilerRuntime.EXCEPTION)) {
            var caught = catchType.map(type -> type.asInternalName()).orElse("any");
            violations.add("exception handler not allowed: it catches " + caught);
        }
    }

    private void add(JavaMember member) {
        var descriptor = switch (member) {
            case JavaMethod method -> method.descriptor().descriptorString();
            case JavaField field -> field.descriptor().descriptorString();
        };
        var owner = describe(member.declaringClass().javaClass());
        visibleMembers.put(new MemberKey(owner, member.name(), descriptor, isField(member)), member);
    }

    /// Returns the visible member `reference` names, of the kind of reference it is, or `null` if none.
    private @Nullable JavaMember find(MemberRefEntry reference) {
        var isField = reference instanceof FieldRefEntry;
        var key = new MemberKey(
                reference.owner().asSymbol(),
                reference.name().stringValue(),
                reference.type().stringValue(),
                isField);
        var member = visibleMembers.get(key);
        if (member == null) {
            return null;
        }
        var isInterfaceReference = reference instanceof InterfaceMethodRefEntry;
        return isField || isInterfaceReference == member.ownerIsInterface() ? member : null;
    }

    private static boolean isField(JavaMember member) {
        return member instanceof JavaField;
    }

    private static ClassDesc describe(Class<?> type) {
        return type.describeConstable().orElseThrow();
    }

    private static String describe(MemberRefEntry reference) {
        return reference.owner().asInternalName() + "." + reference.name() + reference.type();
    }

    /// A member reference: its owner, name and descriptor, and whether it is a field.
    private record MemberKey(ClassDesc owner, String name, String descriptor, boolean isField) {}
}
