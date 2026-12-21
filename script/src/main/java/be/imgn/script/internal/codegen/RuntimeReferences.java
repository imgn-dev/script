package be.imgn.script.internal.codegen;

import be.imgn.script.internal.compiler.LinkageRequest;
import be.imgn.script.internal.runtime.CompilerRuntime;
import be.imgn.script.internal.runtime.CompilerRuntime.RuntimeMember;
import be.imgn.script.internal.runtime.FunctionIdentity;
import java.lang.classfile.CodeBuilder;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.DirectMethodHandleDesc;
import java.lang.constant.DynamicCallSiteDesc;
import java.lang.constant.DynamicConstantDesc;
import java.lang.constant.MethodHandleDesc;
import java.lang.constant.MethodTypeDesc;
import org.jspecify.annotations.Nullable;

/// Emits references to the compiler runtime, always through the members [CompilerRuntime] lists, so that generated
/// code cannot reference anything else by accident.
final class RuntimeReferences {

    /// The bootstrap of every linkage constant: `Linkage.entry`, which returns an entry of the unit's linkage list.
    private static final DirectMethodHandleDesc LINKAGE_ENTRY_BOOTSTRAP = MethodHandleDesc.ofMethod(
            DirectMethodHandleDesc.Kind.STATIC,
            CompilerRuntime.LINKAGE_ENTRY.owner(),
            CompilerRuntime.LINKAGE_ENTRY.name(),
            CompilerRuntime.LINKAGE_ENTRY.type());

    /// The bootstrap of every call of a host function: `Linkage.callSite`, which returns the call site that is an entry
    /// of the unit's linkage list.
    private static final DirectMethodHandleDesc LINKAGE_CALL_SITE_BOOTSTRAP = MethodHandleDesc.ofMethod(
            DirectMethodHandleDesc.Kind.STATIC,
            CompilerRuntime.LINKAGE_CALL_SITE.owner(),
            CompilerRuntime.LINKAGE_CALL_SITE.name(),
            CompilerRuntime.LINKAGE_CALL_SITE.type());

    /// The name of the dynamic constant of the VM services; the name only documents a constant in the class file.
    private static final String SERVICES_CONSTANT_NAME = "services";

    /// The name of the dynamic constant of the VM's random generator: the namespace's name (plan amendment 1).
    private static final String RANDOM_CONSTANT_NAME = "random";

    /// The name of the dynamic constant of the VM's return registers; the name only documents a constant in the class
    /// file.
    private static final String RETURN_REGISTERS_CONSTANT_NAME = "registers";

    /// The names of the dynamic constants of the VM's pin stack, of a collection shape and of an empty collection; the
    /// names only document the constants in the class file.
    private static final String PIN_STACK_CONSTANT_NAME = "pinStack";

    private static final String COLLECTION_SHAPE_CONSTANT_NAME = "shape";

    private static final String EMPTY_COLLECTION_CONSTANT_NAME = "empty";

    private RuntimeReferences() {}

    /// Pushes the VM's services object.
    static void loadVmServices(EmissionContext context) {
        loadLinkageEntry(context, new LinkageRequest.Services(), SERVICES_CONSTANT_NAME, CompilerRuntime.VM_SERVICES);
    }

    /// Pushes the VM's random generator.
    static void loadRandomGenerator(EmissionContext context) {
        loadLinkageEntry(
                context, new LinkageRequest.Random(), RANDOM_CONSTANT_NAME, CompilerRuntime.DETERMINISTIC_RANDOM);
    }

    /// Pushes the VM's return registers (milestone 4 design 7.4).
    static void loadReturnRegisters(EmissionContext context) {
        loadLinkageEntry(
                context,
                new LinkageRequest.ReturnRegisters(),
                RETURN_REGISTERS_CONSTANT_NAME,
                CompilerRuntime.RETURN_REGISTERS);
    }

    /// Pushes the VM's pin stack (milestone 5 design 3.2).
    static void loadPinStack(EmissionContext context) {
        loadLinkageEntry(context, new LinkageRequest.PinStack(), PIN_STACK_CONSTANT_NAME, CompilerRuntime.PIN_STACK);
    }

    /// Pushes this installation's column shape of the shape descriptor `descriptor` (milestone 5 design 8.4).
    static void loadCollectionShape(EmissionContext context, String descriptor) {
        loadLinkageEntry(
                context,
                new LinkageRequest.CollectionShape(descriptor),
                COLLECTION_SHAPE_CONSTANT_NAME,
                CompilerRuntime.COLUMN_SHAPE);
    }

    /// Pushes this installation's immortal empty storage of the shape descriptor `descriptor` (milestone 5 design
    /// 2.4), an object of the storage class `storageClass`: a `ColumnStorage`, or a `MapStorage` for a map's shape.
    static void loadEmptyCollection(EmissionContext context, String descriptor, ClassDesc storageClass) {
        loadLinkageEntry(
                context, new LinkageRequest.EmptyCollection(descriptor), EMPTY_COLLECTION_CONSTANT_NAME, storageClass);
    }

    /// Pushes the VM's storage of the host array `request` (milestone 5 design 6.4), through a linkage constant named
    /// `constantName`, which must be a valid name in a class file.
    static void loadHostArray(EmissionContext context, LinkageRequest.HostArray request, String constantName) {
        loadLinkageEntry(context, request, constantName, CompilerRuntime.COLUMN_STORAGE);
    }

    /// Pushes the cell of the variable `request`, an object of class `cellClass`, through a linkage constant named
    /// `constantName`, which must be a valid name in a class file.
    static void loadCell(EmissionContext context, LinkageRequest request, String constantName, ClassDesc cellClass) {
        loadLinkageEntry(context, request, constantName, cellClass);
    }

    /// Pushes the engine's exception mapping of the mapped Java member `request` (milestone 3 design 7.5), through a
    /// linkage constant named `constantName`, which must be a valid name in a class file.
    static void loadExceptionMapping(
            EmissionContext context, LinkageRequest.ExceptionMapping request, String constantName) {
        loadLinkageEntry(context, request, constantName, CompilerRuntime.EXCEPTION_MAPPING);
    }

    /// Pushes the linkage entry of `request`, numbered at its first use in the unit. It is a dynamic constant, so after
    /// the first execution the JIT treats it as a constant.
    private static void loadLinkageEntry(
            EmissionContext context, LinkageRequest request, String constantName, ClassDesc type) {
        loadLinkageEntry(context.code(), context.linkage().indexOf(request), constantName, type);
    }

    /// Pushes entry `index` of the unit's linkage list, an object of class `type`, through a linkage constant
    /// named `constantName`, which must be a valid name in a class file: for a unit whose linkage list is known
    /// before its code is generated, such as the bridge unit of a struct global ([GlobalBridgeEmitter]).
    static void loadLinkageEntry(CodeBuilder code, int index, String constantName, ClassDesc type) {
        code.ldc(DynamicConstantDesc.ofNamed(LINKAGE_ENTRY_BOOTSTRAP, constantName, type, index));
    }

    /// Calls the host function, or raises the event, `request` names with the arguments on the stack, through
    /// an `invokedynamic` named `callName`, which must be a valid name in a class file, whose call site is the
    /// function's linkage entry (design 3.3), in the call site's method ([LinkSites#invoke]). The bootstrap runs
    /// once per call site, when `Vm.prepare()` links the unit or at the call's first run; afterwards the call goes
    /// straight to the call site's target.
    static void invokeHostFunction(
            EmissionContext context, LinkageRequest request, String callName, MethodTypeDesc type) {
        var index = context.linkage().indexOf(request);
        LinkSites.invoke(context.code(), DynamicCallSiteDesc.of(LINKAGE_CALL_SITE_BOOTSTRAP, callName, type, index));
    }

    /// Returns how the name of a call or a linkage constant writes the module `moduleName`: its segments joined by
    /// `$`, since a `.` may not appear in a member name of a class file (`monsters$skeleton` for
    /// `monsters.skeleton`). The name only labels the call or constant, whose linkage entry is found by index.
    static String memberNameOf(String moduleName) {
        return moduleName.replace('.', '$');
    }

    /// Calls the function of another module `request` names through its script call site (milestone 6 design
    /// 6.6), with the arguments on the stack: an `invokedynamic` named [CompilerRuntime#SCRIPT_CALL_PREFIX], the
    /// module and the method.
    static void invokeScriptFunction(EmissionContext context, LinkageRequest.ImportedFunction request) {
        var index = context.linkage().indexOf(request);
        var callName = CompilerRuntime.SCRIPT_CALL_PREFIX + memberNameOf(request.module()) + "$" + request.methodName();
        LinkSites.invoke(
                context.code(),
                DynamicCallSiteDesc.of(LINKAGE_CALL_SITE_BOOTSTRAP, callName, request.descriptor(), index));
    }

    /// Calls the function of the module a console snippet is compiled in that `request` names, private or exported,
    /// through the console's call site (milestone 9 design 5.2), with the arguments on the stack: an
    /// `invokedynamic` named as [#invokeScriptFunction] names one, a script call, which writes the return
    /// registers. The snippet's class names no class of the module.
    static void invokeModuleMethod(EmissionContext context, LinkageRequest.ModuleMethod request) {
        var index = context.linkage().indexOf(request);
        var callName = CompilerRuntime.SCRIPT_CALL_PREFIX + memberNameOf(request.module()) + "$" + request.methodName();
        LinkSites.invoke(
                context.code(),
                DynamicCallSiteDesc.of(LINKAGE_CALL_SITE_BOOTSTRAP, callName, request.descriptor(), index));
    }

    /// Calls the function another module published at the path of `request` (milestone 6 design 7.2), with the
    /// arguments on the stack, through the path's call site, whose target is the script call site of the module
    /// that owns the path: an `invokedynamic` of type `type`, the function's method type, named
    /// [CompilerRuntime#SCRIPT_CALL_PREFIX], `global` and the path, a script call, which writes the return
    /// registers. No module is named `global`, a keyword.
    static void invokePublishedFunction(
            EmissionContext context, LinkageRequest.GlobalFunction request, MethodTypeDesc type) {
        var index = context.linkage().indexOf(request);
        var callName = CompilerRuntime.SCRIPT_CALL_PREFIX + FunctionIdentity.GLOBAL_MODULE + "$" + request.path();
        LinkSites.invoke(context.code(), DynamicCallSiteDesc.of(LINKAGE_CALL_SITE_BOOTSTRAP, callName, type, index));
    }

    /// Pushes the VM's immortal value of the path of a function another module published, `request` (milestone 6
    /// design 1.4, 2.1), through a linkage constant named `global` and the path.
    static void loadPathValue(EmissionContext context, LinkageRequest.GlobalFunctionValue request) {
        var name = FunctionIdentity.GLOBAL_MODULE + "$" + request.path();
        loadLinkageEntry(context, request, name, CompilerRuntime.FUNCTION_VALUE);
    }

    /// Pushes this installation's immortal value of the lambda `request`, which captures nothing (milestone 6
    /// design 1.2 rule 5), through a linkage constant named after the lambda's method.
    static void loadLambdaConstant(EmissionContext context, LinkageRequest.LambdaConstant request) {
        loadLinkageEntry(context, request, request.methodName(), CompilerRuntime.FUNCTION_VALUE);
    }

    /// Pushes this installation's slot of the lambda `request` (milestone 6 design 2.1), through a linkage
    /// constant named after the lambda's method.
    static void loadFunctionSlot(EmissionContext context, LinkageRequest.FunctionSlotEntry request) {
        loadLinkageEntry(context, request, request.methodName(), CompilerRuntime.FUNCTION_SLOT);
    }

    /// Pushes the installation's subscriber of the event of `request` (milestone 6 design 9.3), through a linkage
    /// constant named `events$` and the event's path, each `.` replaced by `$`.
    static void loadEventSubscriber(EmissionContext context, LinkageRequest.EventSubscriber request) {
        var name = "events$" + request.path().replace('.', '$');
        loadLinkageEntry(context, request, name, CompilerRuntime.EVENT_SUBSCRIBER);
    }

    /// Pushes the starter of coroutines of the module of `request` (milestone 10 design 4.1), through a linkage
    /// constant named `starter$`, or `owningStarter$` for the owning one, and the module.
    static void loadCoroutineStarter(EmissionContext context, LinkageRequest.CoroutineStarter request) {
        var name = (request.owning() ? "owningStarter$" : "starter$") + memberNameOf(request.module());
        loadLinkageEntry(context, request, name, CompilerRuntime.COROUTINE_STARTER);
    }

    /// Pushes the VM's converter of function values to the host functional interface of `request` (milestone 6
    /// design 5.2), through a linkage constant named after the interface.
    static void loadJavaAdapter(EmissionContext context, LinkageRequest.JavaAdapter request) {
        loadLinkageEntry(
                context,
                request,
                request.functionalInterface().javaClass().getSimpleName(),
                CompilerRuntime.JAVA_ADAPTER);
    }

    /// Pushes the immortal value of the named function `request` (milestone 6 design 2.2), through a linkage
    /// constant named after the function, and after its module for a function of another module.
    static void loadFunctionConstant(EmissionContext context, LinkageRequest.FunctionConstant request) {
        var name = request.module().equals(context.moduleName())
                ? request.functionName()
                : memberNameOf(request.module()) + "$" + request.functionName();
        loadLinkageEntry(context, request, name, CompilerRuntime.FUNCTION_VALUE);
    }

    /// Calls the target of the function value under the arguments on the stack, `invokeExact` of the method
    /// handle under it, with the descriptor `type`, `(FunctionValue, P...)R` (milestone 6 design 2.3).
    static void invokeFunctionValue(CodeBuilder code, MethodTypeDesc type) {
        if (!CompilerRuntime.isFunctionValueCall(ConstantDescs.CD_MethodHandle, CompilerRuntime.INVOKE_EXACT, type)) {
            throw new IllegalArgumentException("not the type of a call through a function value: " + type);
        }
        code.invokevirtual(ConstantDescs.CD_MethodHandle, CompilerRuntime.INVOKE_EXACT, type);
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

    /// Emits the call of `member`, its operands on the stack, in a unit whose linkage list is `meter` in a metered
    /// compile, `null` in an unmetered one: a metered compile calls `member`'s metered twin instead, if it has one
    /// (milestone 8 design MT6, 4.3), after pushing the meter when the twin takes it.
    static void invokeRuntime(CodeBuilder code, RuntimeMember member, @Nullable LinkageTable meter) {
        var called = meter == null ? member : CompilerRuntime.meteredTwin(member);
        var parameters = called.type().parameterList();
        if (meter != null && !parameters.isEmpty() && parameters.getLast().equals(CompilerRuntime.METER)) {
            MeterEmitter.loadMeter(code, meter);
        }
        if (called.kind() == CompilerRuntime.MemberKind.INSTANCE_METHOD) {
            invokeVirtual(code, called);
        } else {
            invokeStatic(code, called);
        }
    }

    /// Emits the call of `member` as [#invokeRuntime(CodeBuilder, RuntimeMember, LinkageTable)] does, in the
    /// method `context` emits.
    static void invokeRuntime(EmissionContext context, RuntimeMember member) {
        invokeRuntime(context.code(), member, context.metering() == null ? null : context.linkage());
    }
}
