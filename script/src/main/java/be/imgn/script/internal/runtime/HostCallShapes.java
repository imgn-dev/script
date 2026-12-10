package be.imgn.script.internal.runtime;

import be.imgn.script.ScriptTrap;
import be.imgn.script.internal.codegen.ModuleClassEmitter;
import be.imgn.script.internal.compiler.GeneratedClass;
import be.imgn.script.internal.java.JavaClasses;
import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.TypeKind;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.DirectMethodHandleDesc;
import java.lang.constant.DynamicCallSiteDesc;
import java.lang.constant.MethodHandleDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.ConstantCallSite;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandleProxies;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.MutableCallSite;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/// Pre-links the call shapes of host functions (design 10.2, plan amendments 4 and 24).
///
/// The first execution of an `invokedynamic` whose call site has a method type of a new shape (its erased form) makes
/// the JDK spin and initialise hidden `LambdaForm` classes, at the depth where the instruction first runs. A script
/// may make that first call deep in a recursion, where a [StackOverflowError] during class initialisation would leave
/// a JDK class unusable for the rest of the process. So when a host function is defined, at the host's depth, its
/// shape is linked once per process by a tiny generated **linker unit**: a class `script.$linker` whose methods run
/// `invokedynamic` instructions of that shape, through the same bootstrap and the same adapters as a script call of a
/// host function. The JDK caches the `LambdaForm`s by shape, so script code that later links the shape spins nothing.
///
/// HotSpot links a [MutableCallSite] (a VM's host function) and a [ConstantCallSite] (an engine's) with different
/// `LambdaForm`s, and the adapters' exception path with others again, so the linker has one method per call-site
/// kind, each with two instructions: one whose target returns normally, and one whose target throws, which ends the
/// method with a trap.
///
/// A shape whose types include declared classes or records (milestone 4 design 8.2) is linked by its erased form,
/// with `Object` in their place, so the linker unit needs no class of the engine and one link serves every engine:
/// the `LambdaForm`s are shared by basic type. `WarmUpCoverageTest` checks that a declared class's shape, first
/// called deep in a recursion after a function of the same erased shape was defined, initialises no class
/// (milestone 3 plan, amendment 22).
final class HostCallShapes {

    /// The binary name of the linker unit's class; its loader is named `script:<linker>`.
    static final String LINKER_CLASS_NAME = ModuleClassEmitter.SCRIPT_PACKAGE + ".$linker";

    /// The method that links the shape against mutable call sites: linkage entries 0 and 1.
    static final String MUTABLE_METHOD_NAME = "$linkMutable";

    /// The method that links the shape against constant call sites: linkage entries 2 and 3.
    static final String CONSTANT_METHOD_NAME = "$linkConstant";

    private static final String LINKER_UNIT_NAME = "<linker>";

    /// The name of the linker's `invokedynamic` instructions, which only documents them in the class file.
    private static final String CALL_NAME = "linker";

    private static final int MUTABLE_NORMAL_ENTRY = 0;
    private static final int MUTABLE_THROWING_ENTRY = 1;
    private static final int CONSTANT_NORMAL_ENTRY = 2;
    private static final int CONSTANT_THROWING_ENTRY = 3;

    private static final DirectMethodHandleDesc CALL_SITE_BOOTSTRAP = MethodHandleDesc.ofMethod(
            DirectMethodHandleDesc.Kind.STATIC,
            CompilerRuntime.LINKAGE_CALL_SITE.owner(),
            CompilerRuntime.LINKAGE_CALL_SITE.name(),
            CompilerRuntime.LINKAGE_CALL_SITE.type());

    /// The erased shapes linked so far in this process. Two threads may link the same shape at once, which is
    /// harmless; a shape is recorded only once its linker has run, so a failed linking is retried.
    private static final Set<MethodType> LINKED_SHAPES = ConcurrentHashMap.newKeySet();

    private HostCallShapes() {}

    /// Links the shape of `type`, the JVM type of a host function, unless a function of the same shape was linked
    /// before in this process.
    static void ensureLinked(MethodType type) {
        // The linker is generated code: like any script, it runs only after the warm-up.
        WarmUp.ensureDone();
        var shape = type.erase();
        if (LINKED_SHAPES.contains(shape)) {
            return;
        }
        link(shape);
        LINKED_SHAPES.add(shape);
    }

    /// Returns whether `shape`, an erased type, has been linked in this process.
    static boolean isLinked(MethodType shape) {
        return LINKED_SHAPES.contains(shape);
    }

    /// Generates, defines and runs the linker unit of `shape`, an erased type: its calls pass and return only
    /// primitives and [Object]s, so the linker never names a host class (milestone 3 plan, amendment 2), and its
    /// loader sees only the runtime library.
    private static void link(MethodType shape) {
        var normalTarget = HostCallAdapter.adapt(normalTarget(shape));
        var throwingTarget = HostCallAdapter.adapt(throwingTarget(shape));
        var linkageTable = List.<Object>of(
                new MutableCallSite(normalTarget),
                new MutableCallSite(throwingTarget),
                new ConstantCallSite(normalTarget),
                new ConstantCallSite(throwingTarget));
        var linkerClass = new GeneratedClass(LINKER_CLASS_NAME, linkerClassBytes(shape));
        var loader = ModuleInstaller.defineUnit(
                LINKER_UNIT_NAME, List.of(linkerClass), linkageTable, CompilerRuntime.loadableClasses());
        runToTrap(loader, MUTABLE_METHOD_NAME);
        runToTrap(loader, CONSTANT_METHOD_NAME);
    }

    /// Runs the linker method `methodName`, whose second call traps by design.
    private static void runToTrap(ScriptClassLoader loader, String methodName) {
        MethodHandle method;
        try {
            method = MethodHandles.lookup()
                    .findStatic(loader.loadClass(LINKER_CLASS_NAME), methodName, MethodType.methodType(void.class));
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("the generated call-shape linker is not loadable", exception);
        }
        // A Runnable proxy runs the method without the engine's Java code catching Throwable (plan amendment 3).
        try {
            MethodHandleProxies.asInterfaceInstance(Runnable.class, method).run();
        } catch (ScriptTrap expected) {
            return;
        }
        throw new IllegalStateException("the call-shape linker's throwing host function did not trap");
    }

    /// Returns the class of the linker unit of `shape`, an erased type, for tests that verify and audit it.
    static byte[] linkerClassBytes(MethodType shape) {
        var callType = shape.describeConstable().orElseThrow();
        return ModuleClassEmitter.classFileApi(JavaClasses.EMPTY)
                .build(
                        ClassDesc.of(LINKER_CLASS_NAME),
                        classBuilder -> classBuilder
                                .withVersion(ClassFile.JAVA_25_VERSION, 0)
                                .withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL | ClassFile.ACC_SUPER)
                                .withMethodBody(
                                        MUTABLE_METHOD_NAME,
                                        MethodTypeDesc.of(ConstantDescs.CD_void),
                                        ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC,
                                        code -> emitLinkerBody(
                                                code, callType, MUTABLE_NORMAL_ENTRY, MUTABLE_THROWING_ENTRY))
                                .withMethodBody(
                                        CONSTANT_METHOD_NAME,
                                        MethodTypeDesc.of(ConstantDescs.CD_void),
                                        ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC,
                                        code -> emitLinkerBody(
                                                code, callType, CONSTANT_NORMAL_ENTRY, CONSTANT_THROWING_ENTRY)));
    }

    /// Emits a call through the call site of linkage entry `normalEntry`, then one through `throwingEntry`.
    private static void emitLinkerBody(CodeBuilder code, MethodTypeDesc callType, int normalEntry, int throwingEntry) {
        emitCall(code, callType, normalEntry);
        emitCall(code, callType, throwingEntry);
        code.return_();
    }

    /// Emits one call of type `callType` through the call site of linkage entry `entry`, with each argument the
    /// default value of its type, and discards the result.
    private static void emitCall(CodeBuilder code, MethodTypeDesc callType, int entry) {
        for (var parameterType : callType.parameterList()) {
            pushDefaultValue(code, TypeKind.from(parameterType));
        }
        code.invokedynamic(DynamicCallSiteDesc.of(CALL_SITE_BOOTSTRAP, CALL_NAME, callType, entry));
        var resultKind = TypeKind.from(callType.returnType());
        if (resultKind.slotSize() == 1) {
            code.pop();
        } else if (resultKind.slotSize() == 2) {
            code.pop2();
        }
    }

    private static void pushDefaultValue(CodeBuilder code, TypeKind kind) {
        switch (kind) {
            case FLOAT -> code.fconst_0();
            case LONG -> code.lconst_0();
            case DOUBLE -> code.dconst_0();
            case REFERENCE -> code.aconst_null();
            default -> code.iconst_0();
        }
    }

    /// Returns a handle of the erased type `shape` that returns at once: the default value of its return type, or
    /// an object for a reference, which the adapter would reject as `null`.
    private static MethodHandle normalTarget(MethodType shape) {
        if (shape.returnType() == Object.class) {
            return MethodHandles.dropArguments(MethodHandles.constant(Object.class, ""), 0, shape.parameterList());
        }
        return MethodHandles.empty(shape);
    }

    /// Returns a handle of type `type` that throws an exception, which the adapter turns into a trap.
    private static MethodHandle throwingTarget(MethodType type) {
        var thrower = MethodHandles.throwException(type.returnType(), IllegalStateException.class);
        var throwing = MethodHandles.insertArguments(
                thrower, 0, new IllegalStateException("a call-shape linker's host function"));
        return MethodHandles.dropArguments(throwing, 0, type.parameterList());
    }
}
