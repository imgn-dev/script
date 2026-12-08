package be.imgn.script.internal.runtime;

import be.imgn.script.internal.runtime.CompilerRuntime.MemberKind;
import be.imgn.script.internal.runtime.CompilerRuntime.RuntimeMember;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.constantpool.ConstantDynamicEntry;
import java.lang.classfile.constantpool.FieldRefEntry;
import java.lang.classfile.constantpool.InterfaceMethodRefEntry;
import java.lang.classfile.constantpool.InvokeDynamicEntry;
import java.lang.classfile.constantpool.LoadableConstantEntry;
import java.lang.classfile.constantpool.MethodHandleEntry;
import java.lang.classfile.constantpool.MethodRefEntry;
import java.lang.classfile.constantpool.MethodTypeEntry;
import java.lang.classfile.constantpool.ModuleEntry;
import java.lang.classfile.constantpool.PackageEntry;
import java.lang.classfile.constantpool.PoolEntry;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.AccessFlag;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// Checks that a generated class references nothing outside the sandbox (DESIGN.md 5.4).
///
/// It walks the class's constant pool, its bootstrap methods, its own declarations and its code, and reports every
/// reference that the [CompilerRuntime] allowlist does not permit: a class entry for an unlisted type, a member
/// reference that is not listed, a reference to an own method the class does not declare (which would reach an
/// inherited `Object` method), a descriptor mentioning an unlisted type, a bootstrap method that is not a listed
/// bootstrap, a listed member invoked the wrong way, a method handle, method type or class loaded as a value, and
/// fields, static initialisers or native methods (generated classes hold no state).
///
/// The compiler only emits allowed references; this audit is the independent check the script test suite runs on every
/// class it compiles.
public final class SandboxAudit {

    private static final String STATIC_INITIALIZER_NAME = "<clinit>";

    private final ClassModel classModel;
    private final ClassDesc auditedClass;
    private final List<String> violations = new ArrayList<>();

    private SandboxAudit(ClassModel classModel) {
        this.classModel = classModel;
        this.auditedClass = classModel.thisClass().asSymbol();
    }

    /// Returns a description of every violation in `classBytes`; an empty list means the class is allowed.
    public static List<String> violations(byte[] classBytes) {
        var audit = new SandboxAudit(ClassFile.of().parse(classBytes));
        audit.auditConstantPool();
        audit.auditDeclarations();
        audit.auditCode();
        return List.copyOf(audit.violations);
    }

    private void auditConstantPool() {
        var bootstrapHandles = auditBootstrapMethods();
        for (PoolEntry entry : classModel.constantPool()) {
            auditEntry(entry, bootstrapHandles);
        }
    }

    /// Checks every bootstrap method and its arguments, and returns the method handles used as bootstrap methods.
    private Set<MethodHandleEntry> auditBootstrapMethods() {
        var bootstrapHandles = new HashSet<MethodHandleEntry>();
        var attribute = classModel.findAttribute(Attributes.bootstrapMethods());
        if (attribute.isEmpty()) {
            return bootstrapHandles;
        }
        for (var bootstrap : attribute.get().bootstrapMethods()) {
            var handle = bootstrap.bootstrapMethod();
            bootstrapHandles.add(handle);
            var target = handle.reference();
            var member = findMember(
                    target.owner().asSymbol(),
                    target.name().stringValue(),
                    target.type().stringValue());
            if (member == null || member.kind() != MemberKind.BOOTSTRAP_METHOD) {
                violations.add(
                        "bootstrap method not allowed: " + describe(target.owner(), target.name(), target.type()));
            }
            bootstrap.arguments().forEach(this::auditBootstrapArgument);
        }
        return bootstrapHandles;
    }

    private void auditBootstrapArgument(LoadableConstantEntry argument) {
        if (argument instanceof ClassEntry
                || argument instanceof MethodHandleEntry
                || argument instanceof MethodTypeEntry) {
            violations.add("bootstrap argument not allowed: " + argument);
        }
    }

    private void auditEntry(PoolEntry entry, Set<MethodHandleEntry> bootstrapHandles) {
        switch (entry) {
            case ClassEntry classEntry -> auditClassEntry(classEntry);
            case FieldRefEntry fieldReference -> auditFieldReference(fieldReference);
            case MethodRefEntry methodReference -> auditMethodReference(methodReference);
            case InterfaceMethodRefEntry interfaceReference ->
                violations.add("interface method reference not allowed: "
                        + describe(interfaceReference.owner(), interfaceReference.name(), interfaceReference.type()));
            case MethodHandleEntry handle -> auditMethodHandle(handle, bootstrapHandles);
            case MethodTypeEntry methodType -> auditDescriptor(methodType.asSymbol(), "method type constant");
            case ConstantDynamicEntry dynamicConstant -> auditType(dynamicConstant.typeSymbol(), "dynamic constant");
            case InvokeDynamicEntry callSite -> auditDescriptor(callSite.typeSymbol(), "dynamic call site");
            case ModuleEntry module ->
                violations.add("module entry not allowed: " + module.name().stringValue());
            case PackageEntry packageEntry -> violations.add("package entry not allowed: " + packageEntry.name());
            default -> {
                // Strings, numbers and name-and-type entries are checked through the entries that use them.
            }
        }
    }

    private void auditClassEntry(ClassEntry classEntry) {
        auditType(classEntry.asSymbol(), "class entry");
    }

    private void auditFieldReference(FieldRefEntry fieldReference) {
        if (!fieldReference.owner().asSymbol().equals(auditedClass)) {
            violations.add("field reference not allowed: "
                    + describe(fieldReference.owner(), fieldReference.name(), fieldReference.type()));
        } else {
            auditType(fieldReference.typeSymbol(), "own field");
        }
    }

    private void auditMethodReference(MethodRefEntry methodReference) {
        var owner = methodReference.owner().asSymbol();
        if (owner.equals(auditedClass)) {
            auditOwnMethodReference(methodReference);
            return;
        }
        var member = findMember(
                owner,
                methodReference.name().stringValue(),
                methodReference.type().stringValue());
        if (member == null) {
            violations.add("method reference not allowed: "
                    + describe(methodReference.owner(), methodReference.name(), methodReference.type()));
        }
    }

    /// A reference to the class's own method must name a method the class declares: otherwise it would resolve to a
    /// method inherited from `Object`, such as `getClass` or `hashCode`.
    private void auditOwnMethodReference(MethodRefEntry methodReference) {
        var isDeclared = classModel.methods().stream()
                .anyMatch(method -> method.methodName().equals(methodReference.name())
                        && method.methodType().equals(methodReference.type()));
        if (!isDeclared) {
            violations.add("reference to an undeclared own method: "
                    + describe(methodReference.owner(), methodReference.name(), methodReference.type()));
        }
        auditDescriptor(methodReference.typeSymbol(), "own method");
    }

    private void auditMethodHandle(MethodHandleEntry handle, Set<MethodHandleEntry> bootstrapHandles) {
        if (!bootstrapHandles.contains(handle)) {
            var target = handle.reference();
            violations.add(
                    "method handle constant not allowed: " + describe(target.owner(), target.name(), target.type()));
        }
    }

    /// Generated classes hold no state (DESIGN.md 5.2): no fields, no static initialiser, and no native methods.
    private void auditDeclarations() {
        classModel.fields().forEach(field -> violations.add("fields are not allowed: " + field.fieldName()));
        for (MethodModel method : classModel.methods()) {
            auditDescriptor(method.methodTypeSymbol(), "method " + method.methodName());
            if (method.methodName().equalsString(STATIC_INITIALIZER_NAME)) {
                violations.add("a static initialiser is not allowed");
            }
            if (method.flags().has(AccessFlag.NATIVE)) {
                violations.add("native methods are not allowed: " + method.methodName());
            }
        }
    }

    /// Checks the code: listed members must be invoked as their kind says (bootstrap methods never), and no method
    /// handle, method type or class may be loaded as a value (it would give script code a `java.lang.invoke` or
    /// `Class` object).
    private void auditCode() {
        for (MethodModel method : classModel.methods()) {
            method.code().ifPresent(this::auditInstructions);
        }
    }

    private void auditInstructions(CodeModel code) {
        for (var element : code) {
            if (element instanceof InvokeInstruction invoke) {
                auditInvokedMember(invoke);
            } else if (element instanceof ConstantInstruction.LoadConstantInstruction load) {
                var constant = load.constantEntry();
                if (constant instanceof MethodHandleEntry || constant instanceof MethodTypeEntry) {
                    violations.add("loading a method handle or method type is not allowed: " + constant);
                } else if (constant instanceof ClassEntry classConstant) {
                    violations.add("loading a Class object is not allowed: " + classConstant.asInternalName());
                }
            }
        }
    }

    private void auditInvokedMember(InvokeInstruction invoke) {
        var target = invoke.method();
        var member = findMember(
                target.owner().asSymbol(),
                target.name().stringValue(),
                target.type().stringValue());
        if (member == null) {
            return;
        }
        var expectedOpcode = switch (member.kind()) {
            case STATIC_METHOD -> Opcode.INVOKESTATIC;
            case INSTANCE_METHOD -> Opcode.INVOKEVIRTUAL;
            case BOOTSTRAP_METHOD -> null;
        };
        if (expectedOpcode != invoke.opcode()) {
            violations.add("member invoked the wrong way (" + invoke.opcode() + "): "
                    + describe(target.owner(), target.name(), target.type()));
        }
    }

    private void auditDescriptor(MethodTypeDesc descriptor, String context) {
        auditType(descriptor.returnType(), context);
        descriptor.parameterList().forEach(parameterType -> auditType(parameterType, context));
    }

    /// Checks a type used as a type: primitives, the audited class itself and the listed operand types, and arrays of
    /// them, are allowed.
    private void auditType(ClassDesc type, String context) {
        var elementType = type;
        while (elementType.isArray()) {
            elementType = elementType.componentType();
        }
        var allowed = elementType.isPrimitive()
                || elementType.equals(auditedClass)
                || CompilerRuntime.isOperandType(elementType);
        if (!allowed) {
            violations.add("type not allowed in " + context + ": " + type.descriptorString());
        }
    }

    private static @Nullable RuntimeMember findMember(ClassDesc owner, String name, String descriptor) {
        if (!descriptor.startsWith("(")) {
            return null;
        }
        return CompilerRuntime.findMember(owner, name, MethodTypeDesc.ofDescriptor(descriptor))
                .orElse(null);
    }

    private static String describe(Object owner, Object name, Object type) {
        return owner + "." + name + type;
    }
}
