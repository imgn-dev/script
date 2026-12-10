package be.imgn.script.internal.runtime;

import static java.lang.constant.ConstantDescs.CD_Class;
import static java.lang.constant.ConstantDescs.CD_List;
import static java.lang.constant.ConstantDescs.CD_MethodHandles_Lookup;
import static java.lang.constant.ConstantDescs.CD_Object;
import static java.lang.constant.ConstantDescs.CD_String;
import static java.lang.constant.ConstantDescs.CD_boolean;
import static java.lang.constant.ConstantDescs.CD_float;
import static java.lang.constant.ConstantDescs.CD_int;
import static java.lang.constant.ConstantDescs.CD_long;
import static java.lang.constant.ConstantDescs.CD_void;
import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Source;
import be.imgn.script.internal.compiler.Compiler;
import be.imgn.script.internal.java.DeclarationOptions;
import be.imgn.script.internal.java.JavaClasses;
import be.imgn.script.internal.java.StructDeclaration;
import be.imgn.script.internal.runtime.support.RuntimeHooks;
import be.imgn.script.internal.semantics.MemberFixtures;
import be.imgn.script.internal.semantics.TypeFixtures;
import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.TypeKind;
import java.lang.constant.ClassDesc;
import java.lang.constant.DirectMethodHandleDesc;
import java.lang.constant.DynamicCallSiteDesc;
import java.lang.constant.DynamicConstantDesc;
import java.lang.constant.MethodHandleDesc;
import java.lang.constant.MethodTypeDesc;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

class SandboxAuditTest {

    private static final ClassDesc PROBE = ClassDesc.of("script.probe");
    private static final ClassDesc BOX = describe(MemberFixtures.Box.class);
    private static final ClassDesc CRATE = describe(MemberFixtures.Crate.class);
    private static final ClassDesc SHAPE = describe(MemberFixtures.Shape.class);
    private static final ClassDesc HIDDEN = ClassDesc.of(MemberFixtures.class.getName() + "$Hidden");
    private static final JavaClasses MEMBERS = MemberFixtures.scope().javaClasses();
    private static final ClassDesc GADGET = describe(GadgetRecord.class);

    @Test
    void rejectsGetClassOnObject() {
        assertRejected(code -> code.aconst_null()
                .invokevirtual(CD_Object, "getClass", MethodTypeDesc.of(CD_Class))
                .pop());
    }

    @Test
    void rejectsClassForName() {
        assertRejected(code -> code.ldc("java.lang.Runtime")
                .invokestatic(CD_Class, "forName", MethodTypeDesc.of(CD_Class, CD_String))
                .pop());
    }

    @Test
    void rejectsLookupMethods() {
        assertRejected(code -> code.aconst_null()
                .invokevirtual(CD_MethodHandles_Lookup, "lookupClass", MethodTypeDesc.of(CD_Class))
                .pop());
    }

    @Test
    void rejectsSystemOut() {
        assertRejected(
                code -> code.getstatic(ClassDesc.of("java.lang.System"), "out", ClassDesc.of("java.io.PrintStream"))
                        .pop());
    }

    @Test
    void rejectsUnlistedMembersOfListedOwners() {
        assertRejected(code -> code.ldc("x")
                .invokevirtual(CD_String, "intern", MethodTypeDesc.of(CD_String))
                .pop());
        assertRejected(code -> code.aconst_null()
                .invokestatic(CD_String, "valueOf", MethodTypeDesc.of(CD_String, CD_Object))
                .pop());
        // The bridge method `compareTo(Object)` is not the listed `compareTo(String)`.
        assertRejected(code -> code.ldc("x")
                .ldc("y")
                .invokevirtual(CD_String, "compareTo", MethodTypeDesc.of(CD_int, CD_Object))
                .pop());
        assertRejected(code -> code.new_(CompilerRuntime.VM_SERVICES)
                .dup()
                .aconst_null()
                .invokespecial(
                        CompilerRuntime.VM_SERVICES,
                        "<init>",
                        MethodTypeDesc.of(CD_void, ClassDesc.of("be.imgn.script.PrintSink")))
                .pop());
        // Scripts cannot seed the VM's generator, nor create one of their own.
        assertRejected(code -> code.aconst_null()
                .lconst_0()
                .invokevirtual(CompilerRuntime.DETERMINISTIC_RANDOM, "seed", MethodTypeDesc.of(CD_void, CD_long)));
        assertRejected(code -> code.new_(CompilerRuntime.DETERMINISTIC_RANDOM)
                .dup()
                .lconst_0()
                .invokespecial(CompilerRuntime.DETERMINISTIC_RANDOM, "<init>", MethodTypeDesc.of(CD_void, CD_long))
                .pop());
    }

    /// Only the host entries clear the return registers (milestone 4 design 7.4): generated code that did could drop
    /// a function's result between its write and its caller's read.
    @Test
    void rejectsClearingTheReturnRegisters() {
        assertRejected(code -> code.aconst_null()
                .invokevirtual(CompilerRuntime.RETURN_REGISTERS, "clearReferences", MethodTypeDesc.of(CD_void)));
    }

    /// Recounting, test hooks and the counters only the runtime sets are not for generated code (milestone 5 design
    /// 8.7): a class calling them is rejected, while the listed members of storages are accepted.
    @Test
    void rejectsTheRuntimesOwnMembersOfStorages() {
        var storage = CompilerRuntime.COLUMN_STORAGE;
        assertRejected(code -> code.ldc("x")
                .invokestatic(describe(RuntimeHooks.class), "reach", MethodTypeDesc.of(CD_void, CD_String)));
        assertRejected(code -> code.aconst_null()
                .invokestatic(describe(VmCounts.class), "recount", MethodTypeDesc.of(CD_void, CD_List)));
        assertRejected(code -> code.aconst_null()
                .iconst_1()
                .invokevirtual(storage, "resetCounts", MethodTypeDesc.of(CD_void, CD_int)));
        assertRejected(code -> code.aconst_null()
                .invokestatic(storage, "createEmpty", MethodTypeDesc.of(storage, CompilerRuntime.COLUMN_SHAPE))
                .pop());
        assertAccepted(code -> code.aconst_null()
                .invokestatic(storage, "release", MethodTypeDesc.of(storage, storage))
                .pop());
    }

    /// The identity rule of `f32` patterns goes through `Floats.identical` (milestone 4 design 10.1): no member of
    /// [Float] is listed, while `String.hashCode`, which a switch on `string` literals calls, is.
    @Test
    void rejectsFloatMembersButAcceptsTheMembersOfFloatAndStringPatterns() {
        assertRejected(code -> code.fconst_0()
                .invokestatic(ClassDesc.of("java.lang.Float"), "floatToIntBits", MethodTypeDesc.of(CD_int, CD_float))
                .pop());
        assertAccepted(code -> code.fconst_0()
                .fconst_0()
                .invokestatic(CompilerRuntime.FLOATS, "identical", MethodTypeDesc.of(CD_boolean, CD_float, CD_float))
                .pop());
        assertAccepted(code -> code.ldc("x")
                .invokevirtual(CD_String, "hashCode", MethodTypeDesc.of(CD_int))
                .pop());
    }

    /// `normalized()` calls `VectorMath` with the registers first (milestone 4 design 10.2), but no other member of
    /// the class is listed.
    @Test
    void acceptsTheMethodsOfVectorMath() {
        var normalized = CompilerRuntime.VECTOR_MATH_NORMALIZED_4;
        assertAccepted(code -> code.aconst_null()
                .fconst_0()
                .fconst_0()
                .fconst_0()
                .fconst_0()
                .invokestatic(normalized.owner(), normalized.name(), normalized.type())
                .pop());
        assertRejected(code -> code.aconst_null()
                .fconst_0()
                .invokestatic(
                        CompilerRuntime.VECTOR_MATH,
                        "normalized1",
                        MethodTypeDesc.of(CD_float, CompilerRuntime.RETURN_REGISTERS, CD_float))
                .pop());
    }

    @Test
    void rejectsInterfaceMethodReferences() {
        assertRejected(code -> code.ldc("x")
                .invokeinterface(ClassDesc.of("java.lang.CharSequence"), "length", MethodTypeDesc.of(CD_int))
                .pop());
    }

    @Test
    void rejectsLoadingMethodHandlesAndMethodTypes() {
        var stringEquals = MethodHandleDesc.ofMethod(
                DirectMethodHandleDesc.Kind.VIRTUAL, CD_String, "equals", CompilerRuntime.STRING_EQUALS.type());
        assertRejected(code -> code.ldc(stringEquals).pop());
        assertRejected(code -> code.ldc(MethodTypeDesc.of(CD_Class)).pop());
    }

    @Test
    void rejectsUnlistedBootstraps() {
        var concatenationBootstrap = MethodHandleDesc.ofMethod(
                DirectMethodHandleDesc.Kind.STATIC,
                ClassDesc.of("java.lang.invoke.StringConcatFactory"),
                "makeConcatWithConstants",
                MethodTypeDesc.of(
                        ClassDesc.of("java.lang.invoke.CallSite"),
                        CD_MethodHandles_Lookup,
                        CD_String,
                        ClassDesc.of("java.lang.invoke.MethodType"),
                        CD_String,
                        CD_Object.arrayType()));
        var callSite = DynamicCallSiteDesc.of(
                concatenationBootstrap, "concat", MethodTypeDesc.of(CD_String, CD_String), "\u0001!");
        assertRejected(code -> code.ldc("x").invokedynamic(callSite).pop());

        var nullConstantBootstrap = MethodHandleDesc.ofMethod(
                DirectMethodHandleDesc.Kind.STATIC,
                ClassDesc.of("java.lang.invoke.ConstantBootstraps"),
                "nullConstant",
                MethodTypeDesc.of(CD_Object, CD_MethodHandles_Lookup, CD_String, CD_Class));
        assertRejected(code -> code.ldc(DynamicConstantDesc.ofNamed(nullConstantBootstrap, "value", CD_String))
                .pop());
    }

    @Test
    void rejectsBootstrapOnlyTypesAsOperands() {
        assertRejected(
                code -> code.aconst_null().checkcast(CD_Class.arrayType()).pop());
        assertRejected(code ->
                code.aconst_null().invokestatic(PROBE, "helper", MethodTypeDesc.of(CD_void, CD_MethodHandles_Lookup)));
    }

    @Test
    void rejectsInvokingTheLinkageBootstrapDirectly() {
        assertRejected(code -> code.aconst_null()
                .aconst_null()
                .aconst_null()
                .iconst_0()
                .invokestatic(
                        CompilerRuntime.LINKAGE,
                        CompilerRuntime.LINKAGE_ENTRY.name(),
                        CompilerRuntime.LINKAGE_ENTRY.type())
                .pop());
    }

    @Test
    void rejectsInvokingTheCallSiteBootstrapDirectly() {
        assertRejected(code -> code.aconst_null()
                .aconst_null()
                .aconst_null()
                .iconst_0()
                .invokestatic(
                        CompilerRuntime.LINKAGE,
                        CompilerRuntime.LINKAGE_CALL_SITE.name(),
                        CompilerRuntime.LINKAGE_CALL_SITE.type())
                .pop());
    }

    @Test
    void rejectsLoadingClassObjects() {
        assertRejected(code -> code.ldc(PROBE).pop());
        assertRejected(code -> code.ldc(CD_String).pop());
        assertRejected(code -> code.ldc(CompilerRuntime.VM_SERVICES).pop());
    }

    @Test
    void rejectsReferencesToUndeclaredOwnMethods() {
        // They would resolve to the methods every class inherits from Object.
        assertRejected(code -> code.aconst_null()
                .invokevirtual(PROBE, "hashCode", MethodTypeDesc.of(CD_int))
                .pop());
        assertRejected(code -> code.aconst_null()
                .invokevirtual(PROBE, "toString", MethodTypeDesc.of(CD_String))
                .pop());
    }

    @Test
    void rejectsASuperclassOtherThanObjectAndInterfaces() {
        // Extending a declared class would make its undeclared superclass initialise with the generated class, and
        // own references would resolve to the members both inherit.
        var entity = describe(TypeFixtures.Entity.class);
        var javaClasses = TypeFixtures.scopeDeclaring(TypeFixtures.ENTITY, TypeFixtures.NAMED)
                .javaClasses();
        var subclass = ClassFile.of().build(PROBE, classBuilder -> classBuilder.withSuperclass(entity));
        var implementation = ClassFile.of()
                .build(PROBE, classBuilder -> classBuilder.withInterfaceSymbols(describe(TypeFixtures.Named.class)));

        assertThat(SandboxAudit.violations(subclass, javaClasses))
                .containsExactly("superclass not allowed: " + entity.descriptorString());
        assertThat(SandboxAudit.violations(implementation, javaClasses))
                .containsExactly("interfaces are not allowed: "
                        + TypeFixtures.Named.class.getName().replace('.', '/'));
    }

    @Test
    void rejectsReferencesToOwnFields() {
        // A generated class declares no field, so an own field reference can only resolve to an inherited one: here
        // a static field of the undeclared superclass of the declared class the probe extends.
        var entity = describe(TypeFixtures.Entity.class);
        var javaClasses = TypeFixtures.scopeDeclaring(TypeFixtures.ENTITY).javaClasses();
        var inheritedField = ClassFile.of(ClassFile.StackMapsOption.DROP_STACK_MAPS)
                .build(
                        PROBE,
                        classBuilder -> classBuilder
                                .withSuperclass(entity)
                                .withMethodBody(
                                        "run",
                                        MethodTypeDesc.of(CD_void),
                                        ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC,
                                        code -> code.getstatic(PROBE, "MOTTO", CD_String)
                                                .pop()
                                                .return_()));

        assertThat(SandboxAudit.violations(inheritedField, javaClasses))
                .contains("superclass not allowed: " + entity.descriptorString())
                .anySatisfy(violation -> assertThat(violation)
                        .startsWith("field reference not allowed: ")
                        .contains("MOTTO"));
        assertRejected(code -> code.getstatic(PROBE, "MOTTO", CD_String).pop());
    }

    @Test
    void rejectsListedMembersInvokedTheWrongWay() {
        assertRejected(code -> code.ldc("a")
                .ldc("b")
                .invokestatic(CD_String, "equals", CompilerRuntime.STRING_EQUALS.type())
                .pop());
    }

    @Test
    void rejectsStateAndNativeCode() {
        assertThat(SandboxAudit.violations(ClassFile.of()
                        .build(PROBE, classBuilder -> classBuilder.withField("state", CD_int, ClassFile.ACC_STATIC))))
                .isNotEmpty();
        assertThat(SandboxAudit.violations(ClassFile.of()
                        .build(
                                PROBE,
                                classBuilder -> classBuilder.withMethod(
                                        "<clinit>",
                                        MethodTypeDesc.of(CD_void),
                                        ClassFile.ACC_STATIC,
                                        method -> method.withCode(CodeBuilder::return_)))))
                .isNotEmpty();
        assertThat(SandboxAudit.violations(ClassFile.of()
                        .build(
                                PROBE,
                                classBuilder -> classBuilder.withMethod(
                                        "escape",
                                        MethodTypeDesc.of(CD_void),
                                        ClassFile.ACC_STATIC | ClassFile.ACC_NATIVE,
                                        method -> {}))))
                .isNotEmpty();
    }

    @Test
    void rejectsSynchronisingOnObjects() {
        assertRejected(code -> code.ldc("lock").monitorenter());
        assertRejected(code -> code.ldc("lock").monitorexit());
    }

    /// The compiler only fills new `String` arrays for its helpers; it never reads an array, nor writes to one of
    /// primitives, and the host's arrays are opaque values.
    @Test
    void rejectsArrayInstructionsTheCompilerNeverEmits() {
        assertRejected(code -> code.iconst_1().newarray(TypeKind.INT).pop());
        assertRejected(code -> code.iconst_1()
                .iconst_1()
                .multianewarray(CD_String.arrayType(2), 2)
                .pop());
        assertRejected(code -> code.iconst_1().anewarray(CD_Object).pop());
        assertRejected(code -> code.aconst_null().arraylength().pop());
        assertRejected(code -> code.aconst_null().iconst_0().aaload().pop());
        assertRejected(code -> code.aconst_null().iconst_0().iconst_0().iastore());
    }

    @Test
    void acceptsANewStringArrayFilledWithStrings() {
        assertAccepted(code -> code.iconst_1()
                .anewarray(CD_String)
                .dup()
                .iconst_0()
                .ldc("a")
                .aastore()
                .pop());
    }

    @Test
    void acceptsADynamicConstantLoadedThroughTheLinkageBootstrap() {
        assertAccepted(code -> code.ldc(linkageConstant()).pop());
    }

    /// A host function call (design 4.1): an `invokedynamic` through `Linkage.callSite`, with a linkage index.
    @Test
    void acceptsADynamicCallSiteLinkedThroughTheCallSiteBootstrap() {
        var bootstrap = MethodHandleDesc.ofMethod(
                DirectMethodHandleDesc.Kind.STATIC,
                CompilerRuntime.LINKAGE,
                CompilerRuntime.LINKAGE_CALL_SITE.name(),
                CompilerRuntime.LINKAGE_CALL_SITE.type());
        var callSite = DynamicCallSiteDesc.of(bootstrap, "dice$roll", MethodTypeDesc.of(CD_int, CD_String), 0);

        assertAccepted(code -> code.ldc("d6").invokedynamic(callSite).pop());
    }

    @Test
    void acceptsEveryListedMemberOnItsOwn() {
        for (var member : CompilerRuntime.members()) {
            if (member.kind() == CompilerRuntime.MemberKind.STATIC_METHOD) {
                assertAccepted(code -> code.invokestatic(member.owner(), member.name(), member.type()));
            } else if (member.kind() == CompilerRuntime.MemberKind.INSTANCE_METHOD) {
                assertAccepted(code -> code.invokevirtual(member.owner(), member.name(), member.type()));
            }
        }
    }

    @Test
    void acceptsOwnMembersWithAllowedDescriptors() {
        var bytes = ClassFile.of(ClassFile.StackMapsOption.DROP_STACK_MAPS)
                .build(
                        PROBE,
                        classBuilder -> classBuilder
                                .withMethodBody(
                                        "helper",
                                        MethodTypeDesc.of(CD_String, CD_int),
                                        ClassFile.ACC_STATIC,
                                        code -> code.ldc("x").areturn())
                                .withMethodBody(
                                        "run",
                                        MethodTypeDesc.of(CD_void),
                                        ClassFile.ACC_STATIC,
                                        code -> code.iconst_1()
                                                .invokestatic(PROBE, "helper", MethodTypeDesc.of(CD_String, CD_int))
                                                .pop()
                                                .return_()));

        assertThat(SandboxAudit.violations(bytes)).isEmpty();
    }

    /// With an engine's class table, class entries and descriptors may name its declared classes and boundary
    /// types (milestone 3 design 9.2); without it they may not. A declared class owns only references to its
    /// visible members, which `Object.toString` is not.
    @Test
    void acceptsTheClassesItsEngineDeclaresOnly() {
        var javaClasses = TypeFixtures.scopeDeclaring(TypeFixtures.ENTITY).javaClasses();
        var entity = ClassDesc.of(TypeFixtures.Entity.class.getName());
        var checkcast = probeClass(code -> code.aconst_null().checkcast(entity).pop());
        var ownMethod = ClassFile.of(ClassFile.StackMapsOption.DROP_STACK_MAPS)
                .build(
                        PROBE,
                        classBuilder -> classBuilder.withMethodBody(
                                "same",
                                MethodTypeDesc.of(entity, entity),
                                ClassFile.ACC_STATIC,
                                code -> code.aload(0).areturn()));
        var memberOfEntity = probeClass(code -> code.aconst_null()
                .invokevirtual(entity, "toString", MethodTypeDesc.of(CD_String))
                .pop());
        var undeclared = probeClass(code -> code.aconst_null()
                .checkcast(ClassDesc.of(TypeFixtures.Base.class.getName()))
                .pop());

        assertThat(SandboxAudit.violations(checkcast, javaClasses)).isEmpty();
        assertThat(SandboxAudit.violations(ownMethod, javaClasses)).isEmpty();
        assertThat(SandboxAudit.violations(checkcast)).isNotEmpty();
        assertThat(SandboxAudit.violations(ownMethod)).isNotEmpty();
        assertThat(SandboxAudit.violations(memberOfEntity, javaClasses)).isNotEmpty();
        assertThat(SandboxAudit.violations(undeclared, javaClasses)).isNotEmpty();
    }

    @Test
    void acceptsTheVisibleMembersOfDeclaredClassesUsedTheRightWay() {
        assertAcceptedWithMembers(code -> code.aconst_null().invokevirtual(BOX, "touch", MethodTypeDesc.of(CD_void)));
        assertAcceptedWithMembers(code -> code.iconst_1()
                .invokestatic(BOX, "of", MethodTypeDesc.of(BOX, CD_int))
                .pop());
        assertAcceptedWithMembers(code -> code.aconst_null()
                .invokeinterface(SHAPE, "area", MethodTypeDesc.of(CD_int))
                .pop());
        assertAcceptedWithMembers(code -> code.iconst_1()
                .invokestatic(SHAPE, "square", MethodTypeDesc.of(SHAPE, CD_int), true)
                .pop());
        assertAcceptedWithMembers(
                code -> code.aconst_null().getfield(BOX, "size", CD_int).pop());
        assertAcceptedWithMembers(code -> code.getstatic(BOX, "MAX", CD_int).pop());
        assertAcceptedWithMembers(code -> code.new_(BOX)
                .dup()
                .iconst_1()
                .invokespecial(BOX, "<init>", MethodTypeDesc.of(CD_void, CD_int))
                .pop());
        assertAcceptedWithMembers(code -> catching(code, CompilerRuntime.EXCEPTION));
    }

    @Test
    void rejectsMembersDeclaredClassesDoNotMakeVisible() {
        assertRejectedWithMembers(code -> code.aconst_null().invokevirtual(BOX, "hashCode", MethodTypeDesc.of(CD_int)));
        assertRejectedWithMembers(
                code -> code.aconst_null().invokevirtual(BOX, "toString", MethodTypeDesc.of(CD_String)));
        assertRejectedWithMembers(
                code -> code.aconst_null().getfield(BOX, "hidden", CD_int).pop());
        assertRejectedWithMembers(code -> code.aconst_null()
                .invokevirtual(BOX, "getClass", MethodTypeDesc.of(CD_Class))
                .pop());
        // A static field of the undeclared superclass of a declared class, through that class.
        var entity = describe(TypeFixtures.Entity.class);
        var javaClasses = TypeFixtures.scopeDeclaring(TypeFixtures.ENTITY).javaClasses();
        assertThat(SandboxAudit.violations(
                        probeClass(code ->
                                code.getstatic(entity, "MOTTO", CD_String).pop()),
                        javaClasses))
                .isNotEmpty();
    }

    @Test
    void rejectsMembersWithAnotherDescriptor() {
        assertRejectedWithMembers(
                code -> code.aconst_null().lconst_1().invokevirtual(BOX, "grow", MethodTypeDesc.of(BOX, CD_long)));
        assertRejectedWithMembers(
                code -> code.aconst_null().getfield(BOX, "size", CD_long).pop());
    }

    @Test
    void rejectsInheritedMembersReferencedThroughAnotherOwner() {
        // The owner of a reference is the declared class that declares the member, never a subclass.
        assertRejectedWithMembers(code -> code.aconst_null().invokevirtual(CRATE, "touch", MethodTypeDesc.of(CD_void)));
        assertRejectedWithMembers(
                code -> code.aconst_null().getfield(CRATE, "size", CD_int).pop());
    }

    @Test
    void rejectsBoundaryTypesAsOwners() {
        assertRejectedWithMembers(
                code -> code.aconst_null().invokevirtual(HIDDEN, "touch", MethodTypeDesc.of(CD_void)));
    }

    @Test
    void rejectsVisibleMembersUsedTheWrongWay() {
        assertRejectedWithMembers(code -> code.aconst_null().invokestatic(BOX, "touch", MethodTypeDesc.of(CD_void)));
        assertRejectedWithMembers(code -> code.aconst_null().invokespecial(BOX, "touch", MethodTypeDesc.of(CD_void)));
        assertRejectedWithMembers(code -> code.iconst_1().invokevirtual(BOX, "of", MethodTypeDesc.of(BOX, CD_int)));
        assertRejectedWithMembers(
                code -> code.iconst_1().invokestatic(SHAPE, "square", MethodTypeDesc.of(SHAPE, CD_int), false));
        assertRejectedWithMembers(code -> code.aconst_null().invokevirtual(SHAPE, "area", MethodTypeDesc.of(CD_int)));
        assertRejectedWithMembers(
                code -> code.aconst_null().iconst_1().invokevirtual(BOX, "<init>", MethodTypeDesc.of(CD_void, CD_int)));
        assertRejectedWithMembers(code -> code.getstatic(BOX, "size", CD_int).pop());
        assertRejectedWithMembers(
                code -> code.aconst_null().getfield(BOX, "MAX", CD_int).pop());
        assertRejectedWithMembers(code -> code.iconst_1().putstatic(BOX, "MAX", CD_int));
    }

    /// A struct record is a class generated code may name, construct with its canonical constructor and read with
    /// its accessors (milestone 4 design 8.4).
    @Test
    void acceptsTheCanonicalConstructorAndTheAccessorsOfAStructRecord() {
        var javaClasses = withGadgetRecord();
        var constructor = MethodTypeDesc.of(CD_void, CD_int, CD_String);

        assertThat(SandboxAudit.violations(
                        probeClass(code -> code.new_(GADGET)
                                .dup()
                                .iconst_1()
                                .ldc("label")
                                .invokespecial(GADGET, "<init>", constructor)
                                .dup()
                                .invokevirtual(GADGET, "count", MethodTypeDesc.of(CD_int))
                                .pop()
                                .invokevirtual(GADGET, "label", MethodTypeDesc.of(CD_String))
                                .pop()),
                        javaClasses))
                .isEmpty();
        assertThat(SandboxAudit.violations(probeClass(code -> code.new_(GADGET).pop()), MEMBERS))
                .isNotEmpty();
    }

    /// No other member of a struct record is visible: neither its `toString` nor a static method, and its members
    /// are used only the right way.
    @Test
    void rejectsTheOtherMembersOfAStructRecord() {
        var javaClasses = withGadgetRecord();

        assertThat(SandboxAudit.violations(
                        probeClass(code -> code.aconst_null()
                                .invokevirtual(GADGET, "toString", MethodTypeDesc.of(CD_String))
                                .pop()),
                        javaClasses))
                .isNotEmpty();
        assertThat(SandboxAudit.violations(
                        probeClass(code -> code.iconst_1()
                                .invokestatic(GADGET, "of", MethodTypeDesc.of(GADGET, CD_int))
                                .pop()),
                        javaClasses))
                .isNotEmpty();
        assertThat(SandboxAudit.violations(
                        probeClass(code -> code.aconst_null()
                                .invokestatic(GADGET, "count", MethodTypeDesc.of(CD_int))
                                .pop()),
                        javaClasses))
                .isNotEmpty();
        assertThat(SandboxAudit.violations(
                        probeClass(code -> code.aconst_null()
                                .invokevirtual(GADGET, "count", MethodTypeDesc.of(CD_long))
                                .pop()),
                        javaClasses))
                .isNotEmpty();
    }

    @Test
    void rejectsAClassCompiledForALargerEngine() {
        // A table that grants more than the engine declares would be caught: the class audits clean against the
        // engine it was compiled for, and is rejected by the table of an engine that declares less.
        var text = "fn f(crate: Crate) -> i32 { crate.touch(); return new Crate(1).size + crate.contents.size; }";
        var result = Compiler.compile(Source.of("test.script", text), "test", MemberFixtures.scope());
        assertThat(result.hasErrors()).as("%s", result.diagnostics()).isFalse();
        var bytes = result.classes().getFirst().classBytes();
        var withoutCrate = TypeFixtures.scopeDeclaring(MemberFixtures.SHAPE, MemberFixtures.BOX)
                .javaClasses();
        var box = new DeclarationOptions.Builder(MemberFixtures.Box.class);
        box.hide("touch");
        var crate = new DeclarationOptions.Builder(MemberFixtures.Crate.class);
        crate.hide("contents");
        var narrowed = JavaClasses.of(List.of(
                new DeclarationOptions.Builder(MemberFixtures.Shape.class).build(), box.build(), crate.build()));

        assertThat(SandboxAudit.violations(bytes, MEMBERS)).isEmpty();
        assertThat(SandboxAudit.violations(bytes, withoutCrate))
                .anySatisfy(violation -> assertThat(violation)
                        .startsWith("type not allowed in class entry: L"
                                + CRATE.descriptorString().substring(1)))
                .anySatisfy(violation -> assertThat(violation)
                        .startsWith("field reference not allowed")
                        .contains("contents"));
        assertThat(SandboxAudit.violations(bytes, narrowed))
                .anySatisfy(violation -> assertThat(violation)
                        .startsWith("method reference not allowed")
                        .contains("touch"))
                .anySatisfy(violation -> assertThat(violation)
                        .startsWith("field reference not allowed")
                        .contains("contents"));
    }

    @Test
    void rejectsNewOfClassesScriptsCannotConstruct() {
        assertRejectedWithMembers(code -> code.new_(SHAPE).pop());
        assertRejectedWithMembers(code -> code.new_(CD_Object).pop());
        assertRejectedWithMembers(code -> code.new_(BOX)
                .dup()
                .invokespecial(BOX, "<init>", MethodTypeDesc.of(CD_void))
                .pop());
    }

    @Test
    void rejectsHandlersOfAnotherType() {
        // A declared class is a type generated code may name, so only the handler rule rejects it as a catch type.
        for (var catchType : Arrays.asList(BOX, null)) {
            var violations = SandboxAudit.violations(probeClass(code -> catching(code, catchType)), MEMBERS);
            assertThat(violations).singleElement().asString().startsWith("exception handler not allowed");
        }
    }

    private static DynamicConstantDesc<Object> linkageConstant() {
        var bootstrap = MethodHandleDesc.ofMethod(
                DirectMethodHandleDesc.Kind.STATIC,
                CompilerRuntime.LINKAGE,
                CompilerRuntime.LINKAGE_ENTRY.name(),
                CompilerRuntime.LINKAGE_ENTRY.type());
        return DynamicConstantDesc.ofNamed(bootstrap, "services", CompilerRuntime.VM_SERVICES, 0);
    }

    private static void assertRejected(Consumer<CodeBuilder> body) {
        assertThat(SandboxAudit.violations(probeClass(body))).isNotEmpty();
    }

    private static void assertAccepted(Consumer<CodeBuilder> body) {
        assertThat(SandboxAudit.violations(probeClass(body))).isEmpty();
    }

    private static void assertRejectedWithMembers(Consumer<CodeBuilder> body) {
        assertThat(SandboxAudit.violations(probeClass(body), MEMBERS)).isNotEmpty();
    }

    private static void assertAcceptedWithMembers(Consumer<CodeBuilder> body) {
        assertThat(SandboxAudit.violations(probeClass(body), MEMBERS)).isEmpty();
    }

    /// Emits a call of `Box.touch` covered by a handler catching `catchType`, or any throwable if it is `null`.
    private static void catching(CodeBuilder code, @Nullable ClassDesc catchType) {
        var start = code.newBoundLabel();
        code.aconst_null().invokevirtual(BOX, "touch", MethodTypeDesc.of(CD_void));
        var end = code.newBoundLabel();
        var handler = code.newLabel();
        var done = code.newLabel();
        code.goto_(done).labelBinding(handler).athrow().labelBinding(done);
        if (catchType == null) {
            code.exceptionCatchAll(start, end, handler);
        } else {
            code.exceptionCatch(start, end, handler, catchType);
        }
    }

    /// Builds a class whose `run` method holds `body`. The code need not be valid: the audit reads the class file, it
    /// never loads it, so stack maps are not generated.
    private static byte[] probeClass(Consumer<CodeBuilder> body) {
        return ClassFile.of(ClassFile.StackMapsOption.DROP_STACK_MAPS)
                .build(
                        PROBE,
                        classBuilder -> classBuilder.withMethodBody(
                                "run",
                                MethodTypeDesc.of(CD_void),
                                ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC,
                                code -> {
                                    body.accept(code);
                                    code.return_();
                                }));
    }

    private static JavaClasses withGadgetRecord() {
        return JavaClasses.of(
                List.of(), List.of(new StructDeclaration(GadgetRecord.class, StructDeclaration.Kind.STRUCT, "Gadget")));
    }

    private static ClassDesc describe(Class<?> type) {
        return type.describeConstable().orElseThrow();
    }
}
