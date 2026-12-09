package be.imgn.script.internal.runtime;

import static java.lang.constant.ConstantDescs.CD_Class;
import static java.lang.constant.ConstantDescs.CD_MethodHandles_Lookup;
import static java.lang.constant.ConstantDescs.CD_Object;
import static java.lang.constant.ConstantDescs.CD_String;
import static java.lang.constant.ConstantDescs.CD_int;
import static java.lang.constant.ConstantDescs.CD_long;
import static java.lang.constant.ConstantDescs.CD_void;
import static org.assertj.core.api.Assertions.assertThat;

import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeBuilder;
import java.lang.constant.ClassDesc;
import java.lang.constant.DirectMethodHandleDesc;
import java.lang.constant.DynamicCallSiteDesc;
import java.lang.constant.DynamicConstantDesc;
import java.lang.constant.MethodHandleDesc;
import java.lang.constant.MethodTypeDesc;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

class SandboxAuditTest {

    private static final ClassDesc PROBE = ClassDesc.of("script.probe");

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
}
