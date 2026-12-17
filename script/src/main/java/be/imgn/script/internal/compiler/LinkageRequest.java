package be.imgn.script.internal.compiler;

import be.imgn.script.internal.java.DeclaredClass;
import be.imgn.script.internal.runtime.FunctionIdentity;
import be.imgn.script.internal.semantics.CaptureShape;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.vm.Signature.CallableSignature;
import be.imgn.script.internal.vm.Signature.FunctionSignature;
import be.imgn.script.internal.vm.Signature.HostArraySignature;
import be.imgn.script.internal.vm.Signature.ScriptFunctionSignature;
import be.imgn.script.internal.vm.Signature.VariableSignature;
import java.lang.constant.MethodTypeDesc;

/// An entry of a unit's symbolic linkage list (design 2.4): a VM object the unit's code uses, which installation
/// resolves in the VM the unit is installed into. The generated code loads entry `i` of the list with a dynamic
/// constant; the class bytes hold no VM-specific value, so a unit can be installed into several VMs.
public sealed interface LinkageRequest {

    /// The VM's services, used by `print`.
    record Services() implements LinkageRequest {}

    /// The VM's meter (milestone 8 design MT1), which the code of a metered compile charges.
    record Meter() implements LinkageRequest {}

    /// The VM's random generator, used by the functions of `random` (design 8).
    record Random() implements LinkageRequest {}

    /// The VM's return registers, through which script functions return the scalars of a compound value after the
    /// first (milestone 4 design 7.4).
    record ReturnRegisters() implements LinkageRequest {}

    /// The cell of a module variable, which installation creates for the module.
    ///
    /// @param name the variable's name
    /// @param type its type, which decides the class of the cell
    record ModuleVariable(String name, Type type) implements LinkageRequest {}

    /// The cell of a global variable, which the VM owns (design 3.2).
    ///
    /// @param path the variable's path
    /// @param signature its signature when the unit was compiled, which installation has checked is still current
    record GlobalVariable(String path, VariableSignature signature) implements LinkageRequest {}

    /// The cell of one scalar of a global variable of a struct type, which the VM owns (milestone 4 design 7.6).
    ///
    /// @param path the variable's path
    /// @param signature its signature when the unit was compiled, which installation has checked is still current
    /// @param scalar the scalar's index in the layout of the variable's type
    record GlobalScalar(String path, VariableSignature signature, int scalar) implements LinkageRequest {}

    /// The call site of a host function, which the VM owns, or the engine for an engine's function (design 3.3), or
    /// of a function a module published (milestone 6 design 7.2), which the VM owns and whose target is the script
    /// call site of the module that owns the path, so that a replacement retargets it (7.3).
    ///
    /// @param path the function's path
    /// @param signature its signature when the unit was compiled, which installation has checked is still current
    record GlobalFunction(String path, CallableSignature signature) implements LinkageRequest {}

    /// The VM's installation constant of the slot of a published function's path (milestone 6 design 1.4, 2.1,
    /// 7.2): an immortal function value, one per path per VM, whose target is the dynamic invoker of the path's
    /// call site, so that it runs what the path names at each call, a replacement included.
    ///
    /// @param path the function's path
    /// @param signature its signature when the unit was compiled, which installation has checked is still current
    /// @param descriptor the type of the published function's method, `(P...)R`, scalarised
    record GlobalFunctionValue(String path, ScriptFunctionSignature signature, MethodTypeDesc descriptor)
            implements LinkageRequest {}

    /// The exception mapping of a Java method or constructor (milestone 3 design 7.5), which the engine creates when
    /// it is built and its VMs share. Keyed by the member as a call names it (plan amendment 10): the mappings of a
    /// member seen through a subclass include the subclass's own (amendment 36).
    ///
    /// @param seenThrough the declared class the member is seen through: the receiver's class, or the class named
    /// @param memberName the member's Java name, `<init>` for a constructor
    /// @param descriptor the member's erased descriptor
    record ExceptionMapping(DeclaredClass seenThrough, String memberName, MethodTypeDesc descriptor)
            implements LinkageRequest {}

    /// The installation's immortal value of a named function (milestone 6 design 2.1, 10.3): a value of the
    /// function's slot, one per function per installation of its module, whose target is the function's
    /// method with the `FunctionValue` parameter dropped, through its script call site for an exported
    /// function (6.6). A function of the unit's module gets its slot when the unit is installed; one of
    /// another module, which an import or an imported constant names, gets the slot of that module's
    /// installation.
    ///
    /// @param module the name of the module that declares the function
    /// @param functionName the function's name, its identity in the module (design 1.6)
    /// @param methodName the name of the function's method in the module class
    /// @param descriptor the function's method type
    /// @param exported whether the module exports the function, which then has a script call site
    record FunctionConstant(
            String module, String functionName, String methodName, MethodTypeDesc descriptor, boolean exported)
            implements LinkageRequest {}

    /// The script call site of an exported function, method or operator of another module (milestone 6 design
    /// 6.6): a `MutableCallSite` of the method's type, one per method per installation of that module, whose
    /// target is the method itself, which generated code calls with `invokedynamic`.
    ///
    /// @param module the name of the module that declares the function
    /// @param methodName the name of the function's method in that module's class
    /// @param descriptor the method's type
    record ImportedFunction(String module, String methodName, MethodTypeDesc descriptor) implements LinkageRequest {}

    /// The console's call site of a function, method or operator of the module whose scope a snippet is compiled
    /// in, private or exported (milestone 9 design 5.2): a `MutableCallSite` of the method's type, one per method
    /// per installation of that module, created the first time a snippet asks for it, whose target is the method
    /// itself, reached with private access to the module class, and which disabling the module retargets to the
    /// `module disabled` trap. An exported method's is its script call site ([ImportedFunction]).
    ///
    /// @param module the name of the module that declares the function
    /// @param methodName the name of the function's method in that module's class
    /// @param descriptor the method's type
    record ModuleMethod(String module, String methodName, MethodTypeDesc descriptor) implements LinkageRequest {}

    /// The cell of a variable another module exports (milestone 6 design 6.6), which the unit only reads: the
    /// cell of the installation of that module, by name; for a variable of a compound type, one per scalar, named
    /// after its path (`position$x`), as the module's own [ModuleVariable] cells are.
    ///
    /// @param module the name of the module that declares the variable
    /// @param name the variable's name, or its scalar's
    /// @param type its type, or its scalar's, which decides the class of the cell
    record ImportedVariable(String module, String name, Type type) implements LinkageRequest {}

    /// The installation's immortal value of a lambda of the unit that captures nothing (milestone 6 design 1.2
    /// rule 5, 2.2, F3): a value of the lambda's slot, which installation creates, one per lambda per
    /// installation, and whose target is the lambda's method, which takes the value first.
    ///
    /// @param identity the lambda's identity (design 1.6)
    /// @param methodName the name of the lambda's method in the module class
    /// @param descriptor the method's type, `(FunctionValue, P...)R`
    record LambdaConstant(FunctionIdentity identity, String methodName, MethodTypeDesc descriptor)
            implements LinkageRequest {}

    /// The installation's immortal value of a declared event handler of the unit (milestone 6 design 9.2, F9),
    /// whose target is the handler's method with the `FunctionValue` parameter dropped: generated code never
    /// loads it; installation registers it in the VM's registry of the event once the initialiser returns, in
    /// declaration order (plan amendment 94).
    ///
    /// @param identity the handler's identity: its module, `on` and the event's path, and its ordinal among
    ///     the module's handlers of the event (design 1.6)
    /// @param eventPath the event's path, without `events.`
    /// @param methodName the name of the handler's method in the module class, such as `on$entityHit$1`
    /// @param descriptor the method's type, `(P...)V`, the scalars of the event's parameters
    record DeclaredHandler(FunctionIdentity identity, String eventPath, String methodName, MethodTypeDesc descriptor)
            implements LinkageRequest {}

    /// The VM's call site of an event (milestone 6 design 9.4, 9.5), through which a script raises it: its
    /// target dispatches to the event's registry of the VM, with the exception mapping of host functions.
    ///
    /// @param path the event's path, without `events.`
    /// @param signature the event's raise signature, which the engine fixes
    record Event(String path, FunctionSignature signature) implements LinkageRequest {}

    /// The subscriber of an event of the unit's installation (milestone 6 design 9.3, 9.5), through which its
    /// code subscribes handlers: the VM's registry of the event with the installation as the owner of what it
    /// subscribes, one per event per installation.
    ///
    /// @param path the event's path, without `events.`
    record EventSubscriber(String path) implements LinkageRequest {}

    /// The slot of a lambda of the unit that captures (milestone 6 design 2.1, 10.3), from which generated code
    /// creates its values: one per lambda per installation, keyed by the lambda's identity, whose captures have
    /// the layout `captures` and whose target is the lambda's method, linked once the unit is defined.
    ///
    /// @param identity the lambda's identity (design 1.6)
    /// @param methodName the name of the lambda's method in the module class
    /// @param descriptor the method's type, `(FunctionValue, P...)R`
    /// @param captures the layout of the captures of its values
    record FunctionSlotEntry(
            FunctionIdentity identity, String methodName, MethodTypeDesc descriptor, CaptureShape captures)
            implements LinkageRequest {}

    /// The starter of coroutines of the module `module` (milestone 10 design 4.1, 7.2): the VM's scheduler with
    /// the module as the starting module of what it starts, two per module; the unit's module, or the module
    /// whose scope a console snippet is compiled in.
    ///
    /// @param module the starting module's name
    /// @param owning whether it is the starter of `wait f(args)`, whose coroutine keeps its result for its waiter
    ///     (design 4.6), rather than that of `start f(args)`
    record CoroutineStarter(String module, boolean owning) implements LinkageRequest {}

    /// The resume slot of a coroutine function of the unit (milestone 10 design 4.1), from which its start method
    /// creates coroutines: one per function per installation, keyed by its identity, whose frames have the layout
    /// `frame` and whose target is the resume method with the `FunctionValue` parameter dropped, linked once the
    /// unit is defined.
    ///
    /// @param identity the identity of the resume slot
    /// @param methodName the name of the resume method in the module class
    /// @param descriptor the resume method's type, `(CoroutineFrame)I`
    /// @param frame the layout of the frames' variables
    /// @param fingerprint the function's body fingerprint (milestone 10 design 6.2)
    record CoroutineSlot(
            FunctionIdentity identity,
            String methodName,
            MethodTypeDesc descriptor,
            CaptureShape frame,
            long fingerprint)
            implements LinkageRequest {}

    /// The VM's converter of function values to the host functional interface `functionalInterface` (milestone 6
    /// design 5.2), through which the unit passes a function value to Java where the interface is expected.
    ///
    /// @param functionalInterface the interface, a class the engine declares
    record JavaAdapter(DeclaredClass functionalInterface) implements LinkageRequest {}

    /// The VM's pin stack, through which loops and operations protect collections (milestone 5 design 3.2).
    record PinStack() implements CollectionLinkage {}

    /// The column shape of a collection's storages (milestone 5 design 8.4), which each installation of the unit
    /// builds from the descriptor, for literals and `filled`.
    ///
    /// @param descriptor the shape descriptor of the element type (`ColumnLayout`)
    record CollectionShape(String descriptor) implements CollectionLinkage {}

    /// The immortal empty storage of a collection (milestone 5 design 2.4), which each installation of the unit
    /// creates, for empty literals.
    ///
    /// @param descriptor the shape descriptor of the element type (`ColumnLayout`)
    record EmptyCollection(String descriptor) implements CollectionLinkage {}

    /// The VM's storage of a host array of its engine (milestone 5 design 6.4, 8.4), through which a unit reads and
    /// writes the host's arrays in place.
    ///
    /// @param name the host array's path
    /// @param signature its signature, an engine definition that never changes
    record HostArray(String name, HostArraySignature signature) implements CollectionLinkage {}

    /// The entries of the runtime of collections (milestone 5 design 8.4).
    sealed interface CollectionLinkage extends LinkageRequest {}
}
