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
import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import be.imgn.script.CallbackFixtures;
import be.imgn.script.Diagnostic;
import be.imgn.script.Engine;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.codegen.AdapterEmitter;
import be.imgn.script.internal.codegen.EventBridgeEmitter;
import be.imgn.script.internal.codegen.ModuleClassEmitter;
import be.imgn.script.internal.compiler.Compiler;
import be.imgn.script.internal.compiler.CompilerSettings;
import be.imgn.script.internal.java.DeclarationOptions;
import be.imgn.script.internal.java.DeclaredClass;
import be.imgn.script.internal.java.HostLookups;
import be.imgn.script.internal.java.JavaClasses;
import be.imgn.script.internal.java.StructDeclaration;
import be.imgn.script.internal.runtime.support.Counted;
import be.imgn.script.internal.runtime.support.RuntimeHooks;
import be.imgn.script.internal.semantics.CallbackInterfaces;
import be.imgn.script.internal.semantics.CallbackInterfaces.Mapping;
import be.imgn.script.internal.semantics.ExpectedResult;
import be.imgn.script.internal.semantics.MemberFixtures;
import be.imgn.script.internal.semantics.TypeFixtures;
import be.imgn.script.internal.vm.EngineDefinitions;
import be.imgn.script.internal.vm.GlobalScope;
import be.imgn.script.internal.vm.GlobalState;
import be.imgn.script.testsuite.ScriptField;
import be.imgn.script.testsuite.fixtures.Escapes;
import be.imgn.script.testsuite.fixtures.Hero;
import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.TypeKind;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.constantpool.MethodRefEntry;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.DirectMethodHandleDesc;
import java.lang.constant.DynamicCallSiteDesc;
import java.lang.constant.DynamicConstantDesc;
import java.lang.constant.MethodHandleDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.MethodHandleInfo;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

class SandboxAuditTest {

    /// The start of the violation of an element load from an array that is not a column.
    private static final String LOAD_VIOLATION =
            "array instruction on an array that is not a column or a read-only column: ";
    private static final ClassDesc PROBE = ClassDesc.of("script.probe");
    private static final ClassDesc BOX = describe(MemberFixtures.Box.class);
    private static final ClassDesc CRATE = describe(MemberFixtures.Crate.class);
    private static final ClassDesc SHAPE = describe(MemberFixtures.Shape.class);
    private static final ClassDesc HIDDEN = ClassDesc.of(MemberFixtures.class.getName() + "$Hidden");
    private static final JavaClasses MEMBERS = MemberFixtures.scope().javaClasses();
    private static final ClassDesc GADGET = describe(GadgetRecord.class);

    /// A console snippet in a module's scope reaches the module's private functions and variables through its
    /// linkage only (milestone 9 design 5.2): its class passes the audit unchanged, metered or not, and names no
    /// module class.
    @Test
    void acceptsConsoleSnippetsInAModulesScope() {
        var moduleSource = Source.of("combat.script", """
                struct Enemy { hp: i32, fn doubled(self) -> i32 { return self.hp * 2; } }
                var hits = 0;
                var enemies = [Enemy { hp: 3 }];
                fn damage(enemy: Enemy) -> i32 { return enemy.hp; }
                """);
        var snippet = Source.of("line", """
                hits += damage(Enemy { hp: 2 }) + Enemy { hp: 1 }.doubled();
                let f = damage;
                match enemies.find(fn(e) => e.hp > hits) { Some(e) => f(e), None => hits }
                """);
        for (var metered : List.of(false, true)) {
            var settings = CompilerSettings.PRODUCTION.withMetering(metered);
            var module = Compiler.compile(moduleSource, "combat", GlobalScope.EMPTY, settings);
            var compiled = Compiler.compileInModule(
                    snippet,
                    ExpectedResult.CONSOLE,
                    moduleSource,
                    requireNonNull(module.stateSchema()),
                    GlobalScope.EMPTY,
                    settings);

            assertThat(compiled.diagnostics()).isEmpty();
            for (var generated : compiled.classes()) {
                var bytes = generated.classBytes();
                assertThat(SandboxAudit.violations(bytes, JavaClasses.EMPTY, metered))
                        .isEmpty();
                assertThat(ClassFile.of().parse(bytes).constantPool())
                        .noneMatch(entry -> entry instanceof ClassEntry classEntry
                                && classEntry.asInternalName().contains("combat"));
            }
        }
    }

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

    /// Only a metered class may call the meter, and only its four charging methods (milestone 8 plan refinement 5):
    /// an unmetered class that names it, or a metered one that calls its other members, is rejected.
    @Test
    void acceptsOnlyTheChargingMethodsOfTheMeterInAMeteredClass() {
        Consumer<CodeBuilder> charge = code -> code.aconst_null()
                .iconst_1()
                .invokevirtual(CompilerRuntime.METER, "charge", MethodTypeDesc.of(CD_void, CD_int));
        Consumer<CodeBuilder> grant = code -> code.aconst_null()
                .aconst_null()
                .invokevirtual(CompilerRuntime.METER, "grant", MethodTypeDesc.of(CD_void, CD_String));
        Consumer<CodeBuilder> depth = code -> code.aconst_null()
                .invokevirtual(CompilerRuntime.METER, "depth", MethodTypeDesc.of(CD_int))
                .pop();
        assertThat(SandboxAudit.violations(probeClass(charge), JavaClasses.EMPTY, true))
                .isEmpty();
        assertThat(SandboxAudit.violations(probeClass(charge), JavaClasses.EMPTY, false))
                .isNotEmpty();
        assertThat(SandboxAudit.violations(probeClass(grant), JavaClasses.EMPTY, true))
                .isNotEmpty();
        assertThat(SandboxAudit.violations(probeClass(depth), JavaClasses.EMPTY, true))
                .isNotEmpty();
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

    /// The runtime's own members of function values and of the arena are not for generated code (milestone 6
    /// design 12): a class taking a slot's immortal value, reading a value's slot, resetting its holders or
    /// reading the arena is rejected, while the listed members are accepted.
    @Test
    void rejectsTheRuntimesOwnMembersOfFunctionValuesAndTheArena() {
        var value = CompilerRuntime.FUNCTION_VALUE;
        var slot = CompilerRuntime.FUNCTION_SLOT;
        var pinStack = CompilerRuntime.PIN_STACK;
        assertRejected(code -> code.aconst_null()
                .invokevirtual(slot, "immortalValue", MethodTypeDesc.of(value))
                .pop());
        assertRejected(code ->
                code.aconst_null().iconst_1().invokevirtual(value, "resetHolders", MethodTypeDesc.of(CD_void, CD_int)));
        assertRejected(code -> code.aconst_null()
                .invokevirtual(value, "slot", MethodTypeDesc.of(slot))
                .pop());
        assertRejected(code -> code.aconst_null()
                .invokevirtual(pinStack, "arenaTop", MethodTypeDesc.of(CD_int))
                .pop());
        assertRejected(code -> code.aconst_null()
                .iconst_0()
                .invokevirtual(pinStack, "entryAt", MethodTypeDesc.of(describe(Counted.class), CD_int))
                .pop());
        assertAccepted(code -> code.aconst_null()
                .invokevirtual(slot, "newValue", MethodTypeDesc.of(value))
                .invokestatic(value, "release", MethodTypeDesc.of(value, value))
                .pop());
        assertAccepted(code -> code.aconst_null()
                .aconst_null()
                .invokevirtual(pinStack, "pushScoped", MethodTypeDesc.of(value, slot))
                .pop());
    }

    /// The members a lambda's creation and its method use (milestone 6 design 2.1, 12) are accepted: the
    /// `init` writes of a new value's captures, the accessors of its captures, and the reference capture's
    /// `checkcast` to a runtime class.
    @Test
    void acceptsTheMembersOfLambdas() {
        var value = CompilerRuntime.FUNCTION_VALUE;
        var storage = CompilerRuntime.COLUMN_STORAGE;
        assertAccepted(code -> code.aconst_null()
                .iconst_0()
                .iconst_1()
                .invokevirtual(value, "initInt", MethodTypeDesc.of(CD_void, CD_int, CD_int))
                .aconst_null()
                .iconst_0()
                .fconst_1()
                .invokevirtual(value, "initFloat", MethodTypeDesc.of(CD_void, CD_int, CD_float))
                .aconst_null()
                .iconst_0()
                .aconst_null()
                .invokevirtual(value, "initReference", MethodTypeDesc.of(CD_void, CD_int, CD_Object)));
        assertAccepted(code -> code.aconst_null()
                .iconst_0()
                .invokevirtual(value, "intCapture", MethodTypeDesc.of(CD_int, CD_int))
                .pop()
                .aconst_null()
                .iconst_0()
                .invokevirtual(value, "floatCapture", MethodTypeDesc.of(CD_float, CD_int))
                .pop()
                .aconst_null()
                .iconst_0()
                .invokevirtual(value, "referenceCapture", MethodTypeDesc.of(CD_Object, CD_int))
                .checkcast(storage)
                .pop());
    }

    /// A call through a function value is `invokeExact` of the value's target with a descriptor whose first
    /// parameter is `FunctionValue` (milestone 6 design 12); any other descriptor, any other way to obtain or
    /// call a method handle, and another opcode are rejected.
    @Test
    void acceptsOnlyTheCallsThroughFunctionValuesOfMethodHandles() {
        var value = CompilerRuntime.FUNCTION_VALUE;
        var handle = ConstantDescs.CD_MethodHandle;
        assertAccepted(code -> code.aconst_null()
                .dup()
                .invokevirtual(value, "target", MethodTypeDesc.of(handle))
                .swap()
                .iconst_1()
                .invokevirtual(handle, "invokeExact", MethodTypeDesc.of(CD_int, value, CD_int))
                .pop());
        assertRejected(code -> code.aconst_null()
                .iconst_1()
                .invokevirtual(handle, "invokeExact", MethodTypeDesc.of(CD_int, CD_int))
                .pop());
        assertRejected(code -> code.aconst_null()
                .aconst_null()
                .invokevirtual(handle, "invokeExact", MethodTypeDesc.of(CD_Object, CD_Object))
                .pop());
        assertRejected(code -> code.aconst_null()
                .aconst_null()
                .iconst_1()
                .invokevirtual(handle, "invoke", MethodTypeDesc.of(CD_int, value, CD_int))
                .pop());
        assertRejected(code -> code.aconst_null()
                .aconst_null()
                .iconst_1()
                .invokestatic(handle, "invokeExact", MethodTypeDesc.of(CD_int, value, CD_int))
                .pop());
        assertRejected(code -> code.aconst_null()
                .invokevirtual(handle, "type", MethodTypeDesc.of(ConstantDescs.CD_MethodType))
                .pop());
        assertRejected(code -> code.ldc(MethodHandleDesc.ofMethod(
                        DirectMethodHandleDesc.Kind.STATIC,
                        ClassDesc.of("java.lang.Runtime"),
                        "getRuntime",
                        MethodTypeDesc.of(ClassDesc.of("java.lang.Runtime"))))
                .pop());
        assertRejected(code -> code.invokestatic(
                        ConstantDescs.CD_MethodHandles, "lookup", MethodTypeDesc.of(CD_MethodHandles_Lookup))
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

    /// The bootstrap of a host member (design 5.15) may name only a member scripts may use, the way its reference
    /// kind says: a visible member of a declared class, or a type test of one.
    @Test
    void acceptsOnlyHostMembersScriptsMayUse() {
        var javaClasses = JavaClasses.of(List.of(new DeclarationOptions.Builder(Hero.class).build()));
        var hero = Hero.class.getName();
        var tag = hostMember(MethodHandleInfo.REF_invokeVirtual, hero, "tag", "()Ljava/lang/String;");
        var tagAsStatic = hostMember(MethodHandleInfo.REF_invokeStatic, hero, "tag", "()Ljava/lang/String;");
        var hidden = hostMember(MethodHandleInfo.REF_invokeVirtual, hero, "hashCode", "()I");
        var undeclared = hostMember(MethodHandleInfo.REF_invokeVirtual, "java.lang.Runtime", "exit", "(I)V");
        var typeTest = hostMember(0, hero, "isInstance", "(Ljava/lang/Object;)Z");
        var undeclaredTypeTest = hostMember(0, "java.lang.Runtime", "isInstance", "(Ljava/lang/Object;)Z");

        assertThat(SandboxAudit.violations(probeClass(code -> code.invokedynamic(tag)), javaClasses))
                .isEmpty();
        assertThat(SandboxAudit.violations(probeClass(code -> code.invokedynamic(typeTest)), javaClasses))
                .isEmpty();
        for (var rejected : List.of(tagAsStatic, hidden, undeclared, undeclaredTypeTest)) {
            assertThat(SandboxAudit.violations(probeClass(code -> code.invokedynamic(rejected)), javaClasses))
                    .anyMatch(violation -> violation.startsWith("host member not allowed"));
        }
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

    /// The compiler reads and writes only the elements of columns, and fills new `String` arrays for its helpers;
    /// it never makes other arrays, nor reads an array's length, and the host's arrays are opaque values.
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

    /// Generated code reads and writes the elements of the columns that the column accessors return, kept in a local
    /// or on the stack (milestone 5 design 8.3).
    @Test
    void acceptsElementLoadsAndStoresOnEveryColumn() {
        for (var accessor : CompilerRuntime.COLUMN_ACCESSORS) {
            var elementKind = TypeKind.from(accessor.type().returnType().componentType());
            assertAccepted(code -> {
                loadColumn(code, accessor);
                code.astore(0).aload(0).iconst_0().arrayLoad(elementKind);
                popElement(code, elementKind);
                code.aload(0).iconst_0();
                pushZero(code, elementKind);
                code.arrayStore(elementKind);
                loadColumn(code, accessor);
                code.dup().iconst_0().arrayLoad(elementKind);
                popElement(code, elementKind);
                code.iconst_0();
                pushZero(code, elementKind);
                code.arrayStore(elementKind);
            });
        }
    }

    /// A map's read-only arrays (`removed`, `hashes`, `index`) are loaded from, never stored into (design 8.3).
    @Test
    void acceptsLoadsFromTheReadOnlyArraysOfAMap() {
        for (var accessor : CompilerRuntime.READ_ONLY_COLUMN_ACCESSORS) {
            var elementKind = TypeKind.from(accessor.type().returnType().componentType());
            assertAccepted(code -> {
                code.aconst_null().invokevirtual(accessor.owner(), accessor.name(), accessor.type());
                code.astore(0).aload(0).iconst_0().arrayLoad(elementKind).pop();
            });
        }
    }

    @Test
    void rejectsAStoreIntoTheIndexOfAMap() {
        var index = CompilerRuntime.MAP_STORAGE_INDEX_COLUMN;
        assertThat(SandboxAudit.violations(probeClass(code -> code.aconst_null()
                        .invokevirtual(index.owner(), index.name(), index.type())
                        .iconst_0()
                        .iconst_1()
                        .iastore())))
                .containsExactly("array instruction on an array that is not a column: IASTORE in method run");
    }

    /// A local holding a column on one path and a read-only array on another holds neither where they join.
    @Test
    void rejectsALoadFromALocalHoldingAReadOnlyArrayOnOnlyOnePath() {
        var hashes = CompilerRuntime.MAP_STORAGE_HASH_COLUMN;
        assertThat(SandboxAudit.violations(probeClass(code -> {
                    var join = code.newLabel();
                    loadColumn(code, CompilerRuntime.MAP_STORAGE_INT_COLUMN);
                    code.astore(0).iconst_1().ifeq(join);
                    code.aconst_null().invokevirtual(hashes.owner(), hashes.name(), hashes.type());
                    code.astore(0).labelBinding(join);
                    code.aload(0).iconst_0().iaload().pop();
                })))
                .containsExactly(LOAD_VIOLATION + "IALOAD in method run");
    }

    /// A local holding a column on every path into a join, a loop's back edge included, still holds one there.
    @Test
    void acceptsAColumnThatEveryPathKeeps() {
        assertAccepted(code -> {
            var join = code.newLabel();
            var loop = code.newLabel();
            loadColumn(code, CompilerRuntime.COLUMN_STORAGE_INT_COLUMN);
            code.astore(0).iconst_1().ifeq(join).iconst_0().istore(1).labelBinding(join);
            code.labelBinding(loop).aload(0).iconst_0().iaload().ifne(loop);
        });
    }

    /// An array a declared Java method returns may be the host's own: no script can index it (E0288), and the audit
    /// rejects generated code that would.
    @Test
    void rejectsArrayInstructionsOnTheArrayResultOfADeclaredMethod() {
        var escapes = Escapes.class.describeConstable().orElseThrow();
        var heroArray =
                MethodTypeDesc.of(Hero.class.describeConstable().orElseThrow().arrayType());
        var javaClasses = JavaClasses.of(List.of(
                new DeclarationOptions.Builder(Escapes.class).build(),
                new DeclarationOptions.Builder(Hero.class).build()));
        var bytes = probeClass(code -> code.aconst_null()
                .invokevirtual(escapes, "heroArray", heroArray)
                .iconst_0()
                .aaload()
                .pop());

        assertThat(SandboxAudit.violations(bytes, javaClasses))
                .containsExactly(LOAD_VIOLATION + "AALOAD in method run");
    }

    @Test
    void rejectsArrayInstructionsOnParameters() {
        var intArrayParameter = MethodTypeDesc.of(CD_void, CD_int.arrayType());
        assertThat(SandboxAudit.violations(probeMethod(
                        intArrayParameter,
                        code -> code.aload(0).iconst_0().iaload().pop())))
                .containsExactly(LOAD_VIOLATION + "IALOAD in method run");
        assertThat(SandboxAudit.violations(probeMethod(
                        intArrayParameter,
                        code -> code.aload(0).iconst_0().iconst_1().iastore())))
                .containsExactly("array instruction on an array that is not a column: IASTORE in method run");
    }

    /// A local that holds a column on one path and another array on another holds an array of other provenance
    /// where they join.
    @Test
    void rejectsArrayInstructionsOnALocalAlsoStoredFromElsewhere() {
        var bytes = probeMethod(MethodTypeDesc.of(CD_void, CD_int.arrayType(), CD_boolean), code -> {
            var join = code.newLabel();
            code.iload(1).ifeq(join);
            loadColumn(code, CompilerRuntime.COLUMN_STORAGE_INT_COLUMN);
            code.astore(0).labelBinding(join).aload(0).iconst_0().iaload().pop();
        });

        assertThat(SandboxAudit.violations(bytes)).containsExactly(LOAD_VIOLATION + "IALOAD in method run");
    }

    /// `aastore` needs a column or a `String` array the method created; the other stores need a column.
    @Test
    void rejectsStoresIntoOpaqueArraysAndPrimitiveStoresIntoTextArrays() {
        var objectArrayParameter = MethodTypeDesc.of(CD_void, CD_Object.arrayType());
        assertThat(SandboxAudit.violations(probeMethod(
                        objectArrayParameter,
                        code -> code.aload(0).iconst_0().ldc("x").aastore())))
                .containsExactly("array instruction on an array that is not a column or a String array the method "
                        + "created: AASTORE in method run");
        assertThat(SandboxAudit.violations(probeClass(code -> code.iconst_1()
                        .anewarray(CD_String)
                        .iconst_0()
                        .iconst_0()
                        .iastore())))
                .containsExactly("array instruction on an array that is not a column: IASTORE in method run");
    }

    /// The array instructions no column needs stay rejected on columns too.
    @Test
    void rejectsTheOtherArrayInstructionsOnColumns() {
        assertRejected(code -> {
            loadColumn(code, CompilerRuntime.COLUMN_STORAGE_INT_COLUMN);
            code.arraylength().pop();
        });
        assertRejected(code -> {
            loadColumn(code, CompilerRuntime.COLUMN_STORAGE_INT_COLUMN);
            code.iconst_0().caload().pop();
        });
    }

    /// An array instruction that no path reaches, or in code whose stack the audit cannot follow, is rejected,
    /// whatever its operand.
    @Test
    void rejectsArrayInstructionsOnNoPathTheAuditCanFollow() {
        var unreachable = probeClass(code -> {
            var end = code.newLabel();
            code.goto_(end);
            loadColumn(code, CompilerRuntime.COLUMN_STORAGE_INT_COLUMN);
            code.iconst_0().iaload().pop().labelBinding(end);
        });
        var underflow = probeClass(code -> {
            loadColumn(code, CompilerRuntime.COLUMN_STORAGE_INT_COLUMN);
            code.iconst_0().iaload().pop().pop();
        });

        assertThat(SandboxAudit.violations(unreachable))
                .containsExactly("array instruction on no path the audit can follow: IALOAD in method run");
        assertThat(SandboxAudit.violations(underflow))
                .containsExactly("array instruction on no path the audit can follow: IALOAD in method run");
    }

    /// An exception handler starts with the locals of every instruction its range covers: a column there stays one
    /// in the handler unless an instruction of the range stores something else in its local.
    @Test
    void readsTheLocalsOfAHandlersRange() {
        assertThat(SandboxAudit.violations(probeClass(code -> readingInHandler(code, false))))
                .isEmpty();
        assertThat(SandboxAudit.violations(probeClass(code -> readingInHandler(code, true))))
                .containsExactly(LOAD_VIOLATION + "IALOAD in method run");
    }

    /// An array that a call of anything but a column accessor returns is of other provenance, even a method of the
    /// class itself whose result is an `int[]`.
    @Test
    void rejectsArrayInstructionsOnTheArrayResultOfAnUnlistedCall() {
        var ownArray = MethodTypeDesc.of(CD_int.arrayType());
        var bytes = probeClass(code ->
                code.invokestatic(PROBE, "hoard", ownArray).iconst_0().iaload().pop());

        assertThat(SandboxAudit.violations(bytes)).contains(LOAD_VIOLATION + "IALOAD in method run");
    }

    /// A static field holding an array, such as a host's own, is of other provenance: loading it then indexing it
    /// is rejected, whatever else the audit says of the field.
    @Test
    void rejectsArrayInstructionsOnAnArrayReadFromAField() {
        var hoard = describe(Hoard.class);
        var javaClasses = JavaClasses.of(List.of(new DeclarationOptions.Builder(Hoard.class).build()));
        var load = probeClass(code -> code.getstatic(hoard, "values", CD_int.arrayType())
                .iconst_0()
                .iaload()
                .pop());
        var store = probeClass(code -> code.getstatic(hoard, "values", CD_int.arrayType())
                .iconst_0()
                .iconst_1()
                .iastore());

        assertThat(SandboxAudit.violations(load, javaClasses)).contains(LOAD_VIOLATION + "IALOAD in method run");
        assertThat(SandboxAudit.violations(store, javaClasses))
                .contains("array instruction on an array that is not a column: IASTORE in method run");
    }

    /// A host array's columns are the host's own arrays (design 6.3): generated code reaches them only through the
    /// column accessors of the storage its linkage constant gives. A linkage constant typed as an array, which
    /// would hand them over directly, is of other provenance.
    @Test
    void rejectsArrayInstructionsOnALinkageConstantOfArrayType() {
        var bootstrap = MethodHandleDesc.ofMethod(
                DirectMethodHandleDesc.Kind.STATIC,
                CompilerRuntime.LINKAGE,
                CompilerRuntime.LINKAGE_ENTRY.name(),
                CompilerRuntime.LINKAGE_ENTRY.type());
        var floats = DynamicConstantDesc.ofNamed(bootstrap, "particles", CD_float.arrayType(), 0);
        var load = probeClass(code -> code.ldc(floats).iconst_0().faload().pop());
        var store = probeClass(code -> code.ldc(floats).iconst_0().fconst_0().fastore());

        assertThat(SandboxAudit.violations(load)).contains(LOAD_VIOLATION + "FALOAD in method run");
        assertThat(SandboxAudit.violations(store))
                .contains("array instruction on an array that is not a column: FASTORE in method run");
    }

    /// A column stored into another array, a reference column or a `String` array the method created, and read
    /// back is of other provenance: an element read gives no column, whatever its cast.
    @Test
    void rejectsAColumnReadBackFromAnotherArray() {
        var throughColumn = probeClass(code -> {
            loadColumn(code, CompilerRuntime.COLUMN_STORAGE_REFERENCE_COLUMN);
            code.astore(0).aload(0).iconst_0();
            loadColumn(code, CompilerRuntime.COLUMN_STORAGE_INT_COLUMN);
            code.aastore();
            code.aload(0)
                    .iconst_0()
                    .aaload()
                    .checkcast(CD_int.arrayType())
                    .iconst_0()
                    .iaload()
                    .pop();
        });
        var throughText = probeClass(code -> {
            code.iconst_1().anewarray(CD_String).astore(0).aload(0).iconst_0();
            loadColumn(code, CompilerRuntime.COLUMN_STORAGE_INT_COLUMN);
            code.aastore();
            code.aload(0)
                    .iconst_0()
                    .aaload()
                    .checkcast(CD_int.arrayType())
                    .iconst_0()
                    .iaload()
                    .pop();
        });

        assertThat(SandboxAudit.violations(throughColumn)).containsExactly(LOAD_VIOLATION + "IALOAD in method run");
        assertThat(SandboxAudit.violations(throughText)).contains(LOAD_VIOLATION + "IALOAD in method run");
    }

    /// The stores no generated code makes into a map's read-only arrays (`removed`, `hashes`, `index`): only the
    /// runtime writes them (design 4.4, 8.3).
    @Test
    void rejectsStoresIntoEveryReadOnlyArrayOfAMap() {
        for (var accessor : CompilerRuntime.READ_ONLY_COLUMN_ACCESSORS) {
            var elementKind = TypeKind.from(accessor.type().returnType().componentType());
            var bytes = probeClass(code -> {
                code.aconst_null().invokevirtual(accessor.owner(), accessor.name(), accessor.type());
                code.iconst_0();
                pushZero(code, elementKind);
                code.arrayStore(elementKind);
            });

            assertThat(SandboxAudit.violations(bytes))
                    .as(accessor.name())
                    .containsExactly("array instruction on an array that is not a column: "
                            + (elementKind == TypeKind.BOOLEAN ? "BASTORE" : "IASTORE") + " in method run");
        }
    }

    /// `fill` and the host arrays' binding are the runtime's: generated code fills a list through the listed
    /// `ColumnStorage.fill` only, never with `Arrays.fill` on a column, and never binds a host array or sets its
    /// length.
    @Test
    void rejectsFillingAColumnOrBindingAHostArrayOtherThanThroughTheListedMembers() {
        var storage = CompilerRuntime.COLUMN_STORAGE;
        assertRejected(code -> {
            loadColumn(code, CompilerRuntime.COLUMN_STORAGE_INT_COLUMN);
            code.iconst_1()
                    .invokestatic(
                            describe(Arrays.class), "fill", MethodTypeDesc.of(CD_void, CD_int.arrayType(), CD_int));
        });
        assertRejected(code -> code.aconst_null()
                .iconst_1()
                .invokevirtual(storage, "setHostLength", MethodTypeDesc.of(CD_void, CD_int)));
        assertRejected(code -> code.aconst_null()
                .invokestatic(storage, "createHostArray", MethodTypeDesc.of(storage, CompilerRuntime.COLUMN_SHAPE))
                .pop());
        assertAccepted(code -> code.aconst_null().invokevirtual(storage, "fill", MethodTypeDesc.of(CD_void)));
        assertAccepted(code -> code.aconst_null().invokevirtual(storage, "checkNotLent", MethodTypeDesc.of(CD_void)));
    }

    /// The class of an adapter unit (milestone 6 design 5.2) passes the audit with its engine's class table: the
    /// adapters of an interface of scalars and of one taking and returning a struct record; without the table, the
    /// adapter that names the record does not.
    @Test
    void acceptsTheAdapterUnitsOfItsEngine() {
        var javaClasses = JavaClasses.of(
                List.of(
                        new DeclarationOptions.Builder(CallbackFixtures.IntCheck.class).build(),
                        new DeclarationOptions.Builder(CallbackFixtures.PositionShift.class).build()),
                List.of(new StructDeclaration(CallbackFixtures.Spot.class, StructDeclaration.Kind.STRUCT, "Spot")));
        var adapters = new ArrayList<byte[]>();
        for (var declaredClass : javaClasses.declaredClasses()) {
            var mapped = (Mapping.Mapped) requireNonNull(CallbackInterfaces.mappingOf(declaredClass, javaClasses));
            adapters.add(AdapterEmitter.emit(
                    ModuleClassEmitter.SCRIPT_PACKAGE + ".$adapter", mapped.method(), mapped.type(), javaClasses));
        }

        assertThat(adapters).hasSize(2);
        for (var adapter : adapters) {
            assertThat(SandboxAudit.violations(adapter, javaClasses)).isEmpty();
        }
        assertThat(adapters)
                .anySatisfy(
                        adapter -> assertThat(SandboxAudit.violations(adapter)).isNotEmpty());
    }

    /// No conversion hands Java a function that takes a class the engine does not declare (milestone 6 design
    /// 5.1): not as `java.util.function.Function`, seen after erasure, whose method takes an `Object`, and not as
    /// an interface whose method takes a record the engine does not declare. Both are E0292.
    @Test
    void rejectsConversionsToInterfacesOfUndeclaredClasses() {
        var takers = new DeclarationOptions.Builder(Takers.class);
        takers.allowErasedParameters();
        var declarations = List.of(
                new DeclarationOptions.Builder(Function.class).build(),
                new DeclarationOptions.Builder(CallbackFixtures.PositionVisitor.class).build(),
                takers.build());
        var definitions = new EngineDefinitions.Builder();
        List.of(
                        new DeclaredClass(Function.class, "Function"),
                        new DeclaredClass(CallbackFixtures.PositionVisitor.class, "PositionVisitor"),
                        new DeclaredClass(Takers.class, "Takers"))
                .forEach(definitions::declareClass);
        var globals = new GlobalState(definitions.build(JavaClasses.of(declarations))).scope();
        var text = """
                fn same(x: i32) -> i32 { return x; }
                fn see() {}
                Takers.takeFunction(same);
                Takers.takeVisitor(see);
                """;

        var result = Compiler.compile(Source.of("test.script", text), "test", globals);

        assertThat(result.diagnostics())
                .extracting(Diagnostic::code, Diagnostic::message)
                .containsExactly(
                        tuple(
                                "E0292",
                                "a function of type 'fn(i32) -> i32' cannot be passed as 'Function': its method takes"
                                        + " 'Object', which the engine does not declare"),
                        tuple(
                                "E0292",
                                "a function of type 'fn()' cannot be passed as 'PositionVisitor': its method takes"
                                        + " 'Spot', which the engine does not declare"));
    }

    /// Every class the compiler emits passes the analysis: here a module whose sum type holds a list.
    @Test
    void acceptsTheClassesOfAModuleWithCollectionTypes() {
        var text = "enum Squad { Empty, Members(List<i32>) } let squad = Squad.Empty;"
                + " print(\"${1}-${2}-${3}-${4}-${5}\");";
        var result = Compiler.compile(Source.of("test.script", text), "test", MemberFixtures.scope());
        assertThat(result.hasErrors()).as("%s", result.diagnostics()).isFalse();
        for (var compiled : result.classes()) {
            assertThat(SandboxAudit.violations(compiled.classBytes())).isEmpty();
        }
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

    /// A module's class never names another module's class (milestone 6 design 6.7): it reaches another module only
    /// through linkage, so a call, a field or a class constant of another module's class is rejected.
    @Test
    void rejectsReferencesToAnotherModulesClass() {
        var other = ClassDesc.of(ModuleClassEmitter.classNameOf("combat"));

        assertRejected(code ->
                code.invokestatic(other, "hit", MethodTypeDesc.of(CD_int)).pop());
        assertRejected(code -> code.getstatic(other, "state", CD_int).pop());
        assertRejected(code -> code.ldc(other).pop());
    }

    /// A call of another module's function (milestone 6 design 6.6): an `invokedynamic` through `Linkage.callSite`,
    /// named after the script call, with a linkage index.
    @Test
    void acceptsAScriptCallLinkedThroughTheCallSiteBootstrap() {
        var bootstrap = MethodHandleDesc.ofMethod(
                DirectMethodHandleDesc.Kind.STATIC,
                CompilerRuntime.LINKAGE,
                CompilerRuntime.LINKAGE_CALL_SITE.name(),
                CompilerRuntime.LINKAGE_CALL_SITE.type());
        var name = CompilerRuntime.SCRIPT_CALL_PREFIX + "combat$hit";
        var callSite = DynamicCallSiteDesc.of(bootstrap, name, MethodTypeDesc.of(CD_int, CD_int), 0);

        assertAccepted(code -> code.iconst_1().invokedynamic(callSite).pop());
    }

    /// The classes of a module that imports another, calls its functions, takes them as values and reads its
    /// variables pass the audit, and none of them names the other module's class.
    @Test
    void acceptsTheClassesOfAnImporterWhichNameNoOtherModule() {
        var vm = Engine.create().newVm(_ -> {});
        vm.load(Source.of("combat.script", """
                        export struct Hit { damage: i32 }
                        export var hits: List<Hit> = [];
                        export fn hit(damage: i32) -> Hit { return Hit { damage: damage }; }
                        export const picked: fn(i32) -> Hit = hit;
                        """));
        var globals = ApiAccess.factory().runtimeOf(vm).globals();
        var compiled = Compiler.compile(Source.of("game.script", """
                        import combat;
                        let taken = combat.hit;
                        print(combat.hit(1).damage + taken(2).damage + combat.picked(3).damage + combat.hits.length);
                        """), "game", globals.scope());

        assertThat(compiled.diagnostics()).extracting(Diagnostic::message).isEmpty();
        var combatClass = ModuleClassEmitter.classNameOf("combat").replace('.', '/');
        for (var unit : compiled.classes()) {
            assertThat(SandboxAudit.violations(
                            unit.classBytes(), globals.scope().javaClasses()))
                    .isEmpty();
            assertThat(ClassFile.of().parse(unit.classBytes()).constantPool())
                    .noneMatch(entry -> entry instanceof ClassEntry classEntry
                            && classEntry.asInternalName().equals(combatClass));
        }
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

    /// The members of the event registry are the event bridge unit's only (milestone 6 design 9.5): a module's
    /// code may call none of them.
    @Test
    void acceptsTheEventBridgeMembersInTheEventBridgeUnitOnly() {
        for (var member : CompilerRuntime.eventBridgeMembers()) {
            Consumer<CodeBuilder> call = code -> {
                if (member.kind() == CompilerRuntime.MemberKind.STATIC_METHOD) {
                    code.invokestatic(member.owner(), member.name(), member.type());
                } else {
                    code.invokevirtual(member.owner(), member.name(), member.type());
                }
            };
            assertThat(SandboxAudit.violations(probeClass(call)))
                    .as(member.toString())
                    .isNotEmpty();
            assertThat(SandboxAudit.eventBridgeViolations(probeClass(call), MEMBERS))
                    .as(member.toString())
                    .isEmpty();
        }
    }

    /// The event bridge unit's handlers catch a `ScriptTrap` only (milestone 6 design 9.5), which no module's
    /// code may name.
    @Test
    void acceptsAScriptTrapHandlerInTheEventBridgeUnitOnly() {
        Consumer<CodeBuilder> trapHandler = code -> catching(code, CompilerRuntime.SCRIPT_TRAP);

        assertThat(SandboxAudit.eventBridgeViolations(probeClass(trapHandler), MEMBERS))
                .isEmpty();
        assertThat(SandboxAudit.violations(probeClass(trapHandler), MEMBERS)).isNotEmpty();
    }

    @Test
    void rejectsAnyOtherHandlerInTheEventBridgeUnit() {
        assertThat(SandboxAudit.eventBridgeViolations(
                        probeClass(code -> catching(code, ClassDesc.of("java.lang.RuntimeException"))), MEMBERS))
                .contains("exception handler not allowed in the event bridge unit: it catches"
                        + " java/lang/RuntimeException");
        assertThat(SandboxAudit.eventBridgeViolations(probeClass(code -> catching(code, null)), MEMBERS))
                .isNotEmpty();
        assertThat(SandboxAudit.eventBridgeViolations(
                        probeClass(code -> overflowHandler(code, CodeBuilder::athrow)), MEMBERS))
                .isNotEmpty();
    }

    /// A module's code subscribes through its installation's subscriber and cancels through a handle (milestone 6
    /// design 9.3, 12): both members are allowed in any generated class, and neither is the bridge unit's.
    @Test
    void acceptsSubscribingAndCancellingInAModulesCode() {
        for (var member : List.of(CompilerRuntime.EVENT_SUBSCRIBER_SUBSCRIBE, CompilerRuntime.SUBSCRIPTION_CANCEL)) {
            Consumer<CodeBuilder> call = code -> code.invokevirtual(member.owner(), member.name(), member.type());

            assertThat(SandboxAudit.violations(probeClass(call)))
                    .as(member.toString())
                    .isEmpty();
            assertThat(CompilerRuntime.eventBridgeMembers()).doesNotContain(member);
        }
    }

    /// The event bridge mode of the audit is the engine's own bridge unit's (milestone 6 design 9.5, 12): no class
    /// of the engine but the bridge compiler audits in it, so a script module's classes are always audited as any
    /// generated class.
    @Test
    void onlyTheEventBridgeCompilerAuditsInTheEventBridgeMode() throws IOException, URISyntaxException {
        var classes = Path.of(SandboxAudit.class
                .getProtectionDomain()
                .getCodeSource()
                .getLocation()
                .toURI());
        var audit = describe(SandboxAudit.class);
        var callers = new TreeSet<String>();
        try (var files = Files.walk(classes)) {
            for (var file :
                    files.filter(path -> path.toString().endsWith(".class")).toList()) {
                var model = ClassFile.of().parse(Files.readAllBytes(file));
                for (var entry : model.constantPool()) {
                    if (entry instanceof MethodRefEntry method
                            && method.owner().asSymbol().equals(audit)
                            && method.name().equalsString("eventBridgeViolations")) {
                        callers.add(model.thisClass().asInternalName());
                    }
                }
            }
        }

        assertThat(callers).containsExactly(EventBridgeCompiler.class.getName().replace('.', '/'));
    }

    /// The event bridge unit generated for events of every kind of parameter passes its own audit, and not a
    /// module's (milestone 6 design 9.5).
    @Test
    void acceptsTheGeneratedEventBridgeUnit() {
        var events = List.of(
                HostEvents.signatureOf("tick", List.of(ScriptType.F32), MEMBERS),
                HostEvents.signatureOf(
                        "player.named", List.of(ScriptType.STRING, ScriptType.BOOL, ScriptType.I32), MEMBERS),
                HostEvents.signatureOf("touched", List.of(ScriptType.of(MemberFixtures.Box.class)), MEMBERS));
        var bytes = EventBridgeEmitter.emit("script.$events", events, MEMBERS);

        assertThat(SandboxAudit.eventBridgeViolations(bytes, MEMBERS)).isEmpty();
        assertThat(SandboxAudit.violations(bytes, MEMBERS)).isNotEmpty();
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

        // The fixtures' package is exported to script class loaders only if Surefire opens it, as it does when it
        // runs a test class of that package: if not, the class reaches the members through host members, whose
        // bootstraps the audit checks the same way (design 5.15).
        var direct = !HostLookups.needsLookup(MemberFixtures.Crate.class);
        var classEntry = direct
                ? "type not allowed in class entry: L"
                        + CRATE.descriptorString().substring(1)
                : "host member not allowed";
        var fieldReference = direct ? "field reference not allowed" : "host member not allowed";
        var methodReference = direct ? "method reference not allowed" : "host member not allowed";

        assertThat(SandboxAudit.violations(bytes, MEMBERS)).isEmpty();
        assertThat(SandboxAudit.violations(bytes, withoutCrate))
                .anySatisfy(violation -> assertThat(violation).startsWith(classEntry))
                .anySatisfy(violation ->
                        assertThat(violation).startsWith(fieldReference).contains("contents"));
        assertThat(SandboxAudit.violations(bytes, narrowed))
                .anySatisfy(violation ->
                        assertThat(violation).startsWith(methodReference).contains("touch"))
                .anySatisfy(violation ->
                        assertThat(violation).startsWith(fieldReference).contains("contents"));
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

    /// A `StackOverflowError` handler is admitted only when it throws the trap of `Overflows.trap` at once:
    /// rethrowing the overflow, going on after it, or calling anything else first is rejected.
    @Test
    void admitsOnlyTheOverflowHandlerOfAComparison() {
        assertAccepted(code -> overflowHandler(
                code,
                handler -> handler.invokestatic(
                                CompilerRuntime.OVERFLOWS_TRAP.owner(),
                                CompilerRuntime.OVERFLOWS_TRAP.name(),
                                CompilerRuntime.OVERFLOWS_TRAP.type())
                        .athrow()));
        var rejected = List.<Consumer<CodeBuilder>>of(
                handler -> handler.athrow(),
                handler -> handler.pop().return_(),
                handler -> handler.invokestatic(
                                CompilerRuntime.JAVA_BOUNDARY_TRAP.owner(),
                                CompilerRuntime.JAVA_BOUNDARY_TRAP.name(),
                                CompilerRuntime.JAVA_BOUNDARY_TRAP.type())
                        .athrow(),
                handler -> handler.invokestatic(
                                CompilerRuntime.OVERFLOWS_TRAP.owner(),
                                CompilerRuntime.OVERFLOWS_TRAP.name(),
                                CompilerRuntime.OVERFLOWS_TRAP.type())
                        .pop()
                        .return_());
        for (var handlerCode : rejected) {
            assertThat(SandboxAudit.violations(probeClass(code -> overflowHandler(code, handlerCode))))
                    .singleElement()
                    .asString()
                    .startsWith("a StackOverflowError handler must throw the trap of Overflows.trap");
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

    /// Returns the call site of a host member's bootstrap with the static arguments `kind`, `owner`, `member` and
    /// `descriptor`, of type `()V`: the audit never checks it against the member.
    private static DynamicCallSiteDesc hostMember(int kind, String owner, String member, String descriptor) {
        var bootstrap = MethodHandleDesc.ofMethod(
                DirectMethodHandleDesc.Kind.STATIC,
                CompilerRuntime.LINKAGE,
                CompilerRuntime.LINKAGE_HOST_MEMBER.name(),
                CompilerRuntime.LINKAGE_HOST_MEMBER.type());
        return DynamicCallSiteDesc.of(bootstrap, member, MethodTypeDesc.of(CD_void), kind, owner, member, descriptor);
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

    /// Emits code that a handler catching a `StackOverflowError`, whose code `handlerCode` emits, covers.
    private static void overflowHandler(CodeBuilder code, Consumer<CodeBuilder> handlerCode) {
        var start = code.newBoundLabel();
        code.iconst_0().pop();
        var end = code.newBoundLabel();
        var handler = code.newLabel();
        var done = code.newLabel();
        code.goto_(done).labelBinding(handler);
        handlerCode.accept(code);
        code.labelBinding(done);
        code.exceptionCatch(start, end, handler, CompilerRuntime.STACK_OVERFLOW_ERROR);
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

    /// Pushes the column that `accessor` returns of a storage, `null` here: the audit never runs the code.
    private static void loadColumn(CodeBuilder code, CompilerRuntime.RuntimeMember accessor) {
        code.aconst_null().iconst_0().invokevirtual(accessor.owner(), accessor.name(), accessor.type());
    }

    /// Emits a column stored in local 0, a range that calls a method, storing `null` in local 0 first if
    /// `replaceColumn`, and a handler of that range that reads an element of local 0.
    private static void readingInHandler(CodeBuilder code, boolean replaceColumn) {
        loadColumn(code, CompilerRuntime.COLUMN_STORAGE_INT_COLUMN);
        code.astore(0);
        var start = code.newBoundLabel();
        if (replaceColumn) {
            code.aconst_null().astore(0);
        }
        var length = CompilerRuntime.COLUMN_STORAGE_LENGTH;
        code.aconst_null()
                .invokevirtual(length.owner(), length.name(), length.type())
                .pop();
        var end = code.newBoundLabel();
        var handler = code.newLabel();
        var done = code.newLabel();
        code.goto_(done)
                .labelBinding(handler)
                .pop()
                .aload(0)
                .iconst_0()
                .iaload()
                .pop()
                .labelBinding(done);
        code.exceptionCatch(start, end, handler, ClassDesc.of("java.lang.Exception"));
    }

    /// Pushes a zero of the kind of value an array of `elementKind` holds.
    private static void pushZero(CodeBuilder code, TypeKind elementKind) {
        switch (elementKind) {
            case FLOAT -> code.fconst_0();
            case LONG -> code.lconst_0();
            case REFERENCE -> code.aconst_null();
            default -> code.iconst_0();
        }
    }

    private static void popElement(CodeBuilder code, TypeKind elementKind) {
        if (elementKind.slotSize() == 2) {
            code.pop2();
        } else {
            code.pop();
        }
    }

    /// Builds a class whose static method `run`, of type `type`, holds `body`, then returns.
    private static byte[] probeMethod(MethodTypeDesc type, Consumer<CodeBuilder> body) {
        return ClassFile.of(ClassFile.StackMapsOption.DROP_STACK_MAPS)
                .build(
                        PROBE,
                        classBuilder -> classBuilder.withMethodBody(
                                "run", type, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, code -> {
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

    /// A declared class whose methods take interfaces no script function converts to: `Function`, after erasure,
    /// and `PositionVisitor` without its record.
    public static final class Takers {

        private Takers() {}

        /// Does nothing with `function`.
        public static void takeFunction(Function<String, String> function) {}

        /// Does nothing with `visitor`.
        public static void takeVisitor(CallbackFixtures.PositionVisitor visitor) {}
    }

    /// A declared class whose static field holds an array of the host.
    public static final class Hoard {

        /// The host's array.
        @ScriptField
        public static int[] values = {1, 2};

        private Hoard() {}
    }
}
