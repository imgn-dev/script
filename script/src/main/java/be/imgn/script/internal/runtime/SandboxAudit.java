package be.imgn.script.internal.runtime;

import be.imgn.script.internal.java.DeclaredClass;
import be.imgn.script.internal.java.JavaClasses;
import be.imgn.script.internal.runtime.CompilerRuntime.MemberKind;
import be.imgn.script.internal.runtime.CompilerRuntime.RuntimeMember;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeModel;
import java.lang.classfile.Instruction;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.constantpool.ConstantDynamicEntry;
import java.lang.classfile.constantpool.FieldRefEntry;
import java.lang.classfile.constantpool.IntegerEntry;
import java.lang.classfile.constantpool.InterfaceMethodRefEntry;
import java.lang.classfile.constantpool.InvokeDynamicEntry;
import java.lang.classfile.constantpool.LoadableConstantEntry;
import java.lang.classfile.constantpool.MethodHandleEntry;
import java.lang.classfile.constantpool.MethodRefEntry;
import java.lang.classfile.constantpool.MethodTypeEntry;
import java.lang.classfile.constantpool.ModuleEntry;
import java.lang.classfile.constantpool.PackageEntry;
import java.lang.classfile.constantpool.PoolEntry;
import java.lang.classfile.constantpool.StringEntry;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.ExceptionCatch;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.NewObjectInstruction;
import java.lang.classfile.instruction.NewReferenceArrayInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.AccessFlag;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/// Checks that a generated class references nothing outside the sandbox
/// (`docs/design/05-04-compiler-runtime-allowlist.md` 5.4) of the engine it was compiled for (milestone 3 design
/// 9.2).
///
/// It walks the class's constant pool, its bootstrap methods, its own declarations and its code, and reports
/// every reference that the [CompilerRuntime] allowlist does not permit: a class entry or a descriptor
/// mentioning a type that is neither listed, nor declared on the engine (as a class or a struct record), nor
/// one of its boundary types; a member reference that is neither listed, nor a visible member of a declared
/// class, nor the canonical constructor or an accessor of a struct record (milestone 4 design 8.4); a Java
/// member used the wrong way, a `new` of a class scripts cannot construct, or an exception handler of another
/// type than `Exception` ([JavaMemberAudit]), but a `StackOverflowError` handler that throws the trap of
/// `Overflows.trap` at once ([OverflowHandlerAudit]); a reference to an own field, or to an own method the
/// class does not declare (either would reach an inherited member); a bootstrap method that is not a listed
/// bootstrap; a listed member invoked the wrong way; a method handle, method type or class loaded as a value; a
/// superclass other than `Object` and any interface (a generated class inherits nothing); fields, static
/// initialisers or native methods (generated classes hold no state); and the instructions the compiler never
/// emits that lock objects or reach into arrays, and arrays of another type than `String`; and the element
/// loads and stores that [ArrayProvenance] does not admit: generated code reads and writes only the columns of
/// storages, and writes the `String` arrays it creates (milestone 5 design 8.3).
///
/// The compiler only emits allowed references; this audit is the independent check the script test suite runs on every
/// class it compiles.
public final class SandboxAudit {

    /// The number of string arguments of a host member's bootstrap, after its reference kind: owner, name and
    /// descriptor.
    private static final int HOST_MEMBER_STRINGS = 3;

    private static final String STATIC_INITIALIZER_NAME = "<clinit>";

    /// Instructions the compiler never emits that would read or change host state, or allocate what it never
    /// allocates: locking an object (a host's lock included), reading an array's length, reading or writing an
    /// element of an array of a kind no column has (`double`, `char`, `short`), and arrays of primitives or of
    /// several dimensions. The element loads and stores of columns and of `String` arrays are checked by
    /// [ArrayProvenance] instead.
    private static final Set<Opcode> FORBIDDEN_OPCODES = EnumSet.of(
            Opcode.MONITORENTER,
            Opcode.MONITOREXIT,
            Opcode.ARRAYLENGTH,
            Opcode.DALOAD,
            Opcode.CALOAD,
            Opcode.SALOAD,
            Opcode.DASTORE,
            Opcode.CASTORE,
            Opcode.SASTORE,
            Opcode.NEWARRAY,
            Opcode.MULTIANEWARRAY);

    private final ClassModel classModel;
    private final ClassDesc auditedClass;
    private final Set<ClassDesc> engineTypes;
    private final List<String> violations = new ArrayList<>();
    private final JavaMemberAudit javaMembers;

    /// Whether the audited class is an engine's event bridge unit (milestone 6 design 9.5, 12), which may name
    /// `ScriptTrap`, call the members only it may call, and must catch `ScriptTrap` in each handler.
    private final boolean eventBridge;

    /// Whether the audited class is of a metered compile (milestone 8 design MS1), which alone may name the meter
    /// and call its charging methods (plan refinement 5).
    private final boolean metered;

    private SandboxAudit(ClassModel classModel, JavaClasses javaClasses, boolean eventBridge, boolean metered) {
        this.eventBridge = eventBridge;
        this.metered = metered;
        this.classModel = classModel;
        this.auditedClass = classModel.thisClass().asSymbol();
        this.engineTypes = engineTypesOf(javaClasses);
        this.javaMembers = new JavaMemberAudit(javaClasses, violations);
    }

    /// Returns a description of every violation in `classBytes`, a class compiled for an engine that declares no
    /// class; an empty list means the class is allowed.
    public static List<String> violations(byte[] classBytes) {
        return violations(classBytes, JavaClasses.EMPTY);
    }

    /// Returns a description of every violation in `classBytes`, a class compiled for an engine whose Java classes
    /// are `javaClasses`; an empty list means the class is allowed.
    ///
    /// Class entries and descriptors may name the declared classes, the struct records and the boundary types
    /// (design 9.2), and arrays of them. A declared class may own a reference to a member it declares that is
    /// visible, with its exact name and descriptor, and a struct record to its canonical constructor and its
    /// accessors; a boundary type never owns one.
    public static List<String> violations(byte[] classBytes, JavaClasses javaClasses) {
        return audit(classBytes, javaClasses, false, false);
    }

    /// Returns a description of every violation in `classBytes`, a class compiled for an engine whose Java classes
    /// are `javaClasses`, as [#violations(byte[], JavaClasses)] does, metered if `metered` (milestone 8 plan
    /// refinement 5): only a metered class may name the meter, and call its charging methods
    /// ([CompilerRuntime#meterMembers()]); no class may call its other members.
    public static List<String> violations(byte[] classBytes, JavaClasses javaClasses, boolean metered) {
        return audit(classBytes, javaClasses, false, metered);
    }

    /// Returns a description of every violation in `classBytes`, the class of the event bridge unit of an
    /// engine whose Java classes are `javaClasses` (milestone 6 design 9.5, 12): audited as any generated
    /// class, except that it may name `ScriptTrap` and call the members [CompilerRuntime#eventBridgeMembers()]
    /// lists, and that each of its exception handlers must catch `ScriptTrap`, and nothing else.
    public static List<String> eventBridgeViolations(byte[] classBytes, JavaClasses javaClasses) {
        return audit(classBytes, javaClasses, true, false);
    }

    private static List<String> audit(
            byte[] classBytes, JavaClasses javaClasses, boolean eventBridge, boolean metered) {
        var audit = new SandboxAudit(ClassFile.of().parse(classBytes), javaClasses, eventBridge, metered);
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
            if (CompilerRuntime.LINKAGE_HOST_MEMBER.equals(member)) {
                auditHostMember(bootstrap.arguments());
            }
        }
        return bootstrapHandles;
    }

    /// Checks the static arguments of a host member's bootstrap (design 5.15): its reference kind, owner, name and
    /// descriptor must name a member scripts may use the way the kind says ([JavaMemberAudit#isHostMember]).
    private void auditHostMember(List<LoadableConstantEntry> arguments) {
        var strings = arguments.stream()
                .skip(1)
                .map(argument -> argument instanceof StringEntry string ? string.stringValue() : null)
                .toList();
        var allowed = !arguments.isEmpty()
                && arguments.getFirst() instanceof IntegerEntry kind
                && strings.size() == HOST_MEMBER_STRINGS
                && !strings.contains(null)
                && javaMembers.isHostMember(kind.intValue(), strings.get(0), strings.get(1), strings.get(2));
        if (!allowed) {
            var described = arguments.stream()
                    .map(argument -> String.valueOf(argument.constantValue()))
                    .collect(Collectors.joining(" "));
            violations.add("host member not allowed: " + described);
        }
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
            case InterfaceMethodRefEntry interfaceReference -> auditInterfaceMethodReference(interfaceReference);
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

    /// A field reference must name a visible field of a declared class. The audited class declares no field, so a
    /// reference to an own field could only resolve to one it inherits.
    private void auditFieldReference(FieldRefEntry fieldReference) {
        if (!javaMembers.isVisibleMember(fieldReference)) {
            violations.add("field reference not allowed: "
                    + describe(fieldReference.owner(), fieldReference.name(), fieldReference.type()));
        }
    }

    private void auditMethodReference(MethodRefEntry methodReference) {
        var owner = methodReference.owner().asSymbol();
        if (owner.equals(auditedClass)) {
            auditOwnMethodReference(methodReference);
            return;
        }
        if (isFunctionValueCall(methodReference)) {
            return;
        }
        var member = findMember(
                owner,
                methodReference.name().stringValue(),
                methodReference.type().stringValue());
        if (member == null && !javaMembers.isVisibleMember(methodReference)) {
            violations.add("method reference not allowed: "
                    + describe(methodReference.owner(), methodReference.name(), methodReference.type()));
        }
    }

    /// Returns whether `methodReference` is `MethodHandle.invokeExact` with a descriptor whose first parameter
    /// is a `FunctionValue` (milestone 6 design 12): a call of the target of a function value, which only
    /// `FunctionValue.target()` gives. Its other types are checked as any descriptor's.
    private boolean isFunctionValueCall(MethodRefEntry methodReference) {
        var type = methodReference.typeSymbol();
        if (!CompilerRuntime.isFunctionValueCall(
                methodReference.owner().asSymbol(), methodReference.name().stringValue(), type)) {
            return false;
        }
        auditDescriptor(type, "call through a function value");
        return true;
    }

    /// An interface method reference must name a visible method of a declared interface: no listed member is one.
    private void auditInterfaceMethodReference(InterfaceMethodRefEntry reference) {
        if (!javaMembers.isVisibleMember(reference)) {
            violations.add("interface method reference not allowed: "
                    + describe(reference.owner(), reference.name(), reference.type()));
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

    /// Generated classes extend `Object` and implement nothing, so that they inherit no member and initialise no
    /// other class, and they hold no state (`docs/design/05-02-generated-code-and-vm-state.md` 5.2): no fields, no
    /// static initialiser, and no native methods.
    private void auditDeclarations() {
        var superclass = classModel.superclass().map(ClassEntry::asSymbol);
        if (!superclass.equals(Optional.of(ConstantDescs.CD_Object))) {
            violations.add("superclass not allowed: "
                    + superclass.map(ClassDesc::descriptorString).orElse("none"));
        }
        classModel
                .interfaces()
                .forEach(implemented -> violations.add("interfaces are not allowed: " + implemented.asInternalName()));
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

    /// Checks the code: listed members must be invoked as their kind says (bootstrap methods never), no method
    /// handle, method type or class may be loaded as a value (it would give script code a `java.lang.invoke` or
    /// `Class` object), and each element load and store must reach an array its provenance admits.
    private void auditCode() {
        for (MethodModel method : classModel.methods()) {
            method.code().ifPresent(this::auditInstructions);
            method.code().ifPresent(code -> OverflowHandlerAudit.audit(code, violations));
            method.findAttribute(Attributes.code()).ifPresent(code -> ArrayProvenance.audit(method, code, violations));
        }
    }

    private void auditInstructions(CodeModel code) {
        for (var element : code) {
            switch (element) {
                case InvokeInstruction invoke -> {
                    auditInvokedMember(invoke);
                    javaMembers.auditInvoke(invoke);
                }
                case ConstantInstruction.LoadConstantInstruction load -> auditLoadedConstant(load);
                case FieldInstruction field -> javaMembers.auditFieldInstruction(field);
                case NewObjectInstruction newObject -> javaMembers.auditNew(newObject);
                case ExceptionCatch handler -> auditCatch(handler);
                case NewReferenceArrayInstruction newArray -> auditNewArray(newArray);
                case Instruction instruction
                when FORBIDDEN_OPCODES.contains(instruction.opcode()) ->
                    violations.add("instruction not allowed: " + instruction.opcode());
                default -> {
                    // Other instructions reference nothing the constant pool audit has not checked, and reach no
                    // host state but through the members it checks.
                }
            }
        }
    }

    /// Checks an exception handler: in the event bridge unit, it must catch `ScriptTrap`; elsewhere, as
    /// [JavaMemberAudit] says.
    private void auditCatch(ExceptionCatch handler) {
        if (!eventBridge) {
            javaMembers.auditCatch(handler);
            return;
        }
        var catchType = handler.catchType();
        if (catchType.isEmpty() || !catchType.get().asSymbol().equals(CompilerRuntime.SCRIPT_TRAP)) {
            var caught = catchType.map(type -> type.asInternalName()).orElse("any");
            violations.add("exception handler not allowed in the event bridge unit: it catches " + caught);
        }
    }

    /// The compiler only creates arrays of `String`, which its built-in helpers take.
    private void auditNewArray(NewReferenceArrayInstruction newArray) {
        var componentType = newArray.componentType().asSymbol();
        if (!componentType.equals(ConstantDescs.CD_String)) {
            violations.add("array of another type than String not allowed: " + componentType.descriptorString());
        }
    }

    private void auditLoadedConstant(ConstantInstruction.LoadConstantInstruction load) {
        var constant = load.constantEntry();
        if (constant instanceof MethodHandleEntry || constant instanceof MethodTypeEntry) {
            violations.add("loading a method handle or method type is not allowed: " + constant);
        } else if (constant instanceof ClassEntry classConstant) {
            violations.add("loading a Class object is not allowed: " + classConstant.asInternalName());
        }
    }

    private void auditInvokedMember(InvokeInstruction invoke) {
        var target = invoke.method();
        if (CompilerRuntime.isFunctionValueCall(
                        target.owner().asSymbol(), target.name().stringValue(), invoke.typeSymbol())
                && invoke.opcode() != Opcode.INVOKEVIRTUAL) {
            violations.add("call through a function value invoked the wrong way (" + invoke.opcode() + ")");
        }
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

    /// Checks a type used as a type: primitives, the audited class itself, the listed operand types, the engine's
    /// declared classes and boundary types, and arrays of them, are allowed.
    private void auditType(ClassDesc type, String context) {
        var elementType = type;
        while (elementType.isArray()) {
            elementType = elementType.componentType();
        }
        var allowed = elementType.isPrimitive()
                || elementType.equals(auditedClass)
                || CompilerRuntime.isOperandType(elementType)
                || engineTypes.contains(elementType)
                || (eventBridge && elementType.equals(CompilerRuntime.SCRIPT_TRAP))
                || (metered && elementType.equals(CompilerRuntime.METER));
        if (!allowed) {
            violations.add("type not allowed in " + context + ": " + type.descriptorString());
        }
    }

    /// Returns the declared classes, the struct records (milestone 4 design 8.4) and the boundary types of an engine.
    private static Set<ClassDesc> engineTypesOf(JavaClasses javaClasses) {
        var declaredClasses = javaClasses.declaredClasses().stream().map(DeclaredClass::javaClass);
        var structRecords = javaClasses.structRecords().byClass().keySet().stream();
        return Stream.of(declaredClasses, structRecords, javaClasses.boundaryTypes().stream())
                .flatMap(types -> types)
                .map(type -> type.describeConstable().orElseThrow())
                .collect(Collectors.toUnmodifiableSet());
    }

    /// Returns the listed member with this owner, name and descriptor, or, in the event bridge unit, the member
    /// only it may call; `null` if there is none.
    private @Nullable RuntimeMember findMember(ClassDesc owner, String name, String descriptor) {
        if (!descriptor.startsWith("(")) {
            return null;
        }
        var type = MethodTypeDesc.ofDescriptor(descriptor);
        var member = CompilerRuntime.findMember(owner, name, type);
        if (member.isEmpty() && eventBridge) {
            member = CompilerRuntime.findEventBridgeMember(owner, name, type);
        }
        if (member.isEmpty() && metered) {
            member = CompilerRuntime.meterMembers().stream()
                    .filter(candidate ->
                            candidate.owner().equals(owner) && candidate.name().equals(name))
                    .filter(candidate -> candidate.type().descriptorString().equals(descriptor))
                    .findFirst();
        }
        return member.orElse(null);
    }

    private static String describe(Object owner, Object name, Object type) {
        return owner + "." + name + type;
    }
}
