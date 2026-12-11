package be.imgn.script.internal.compiler;

import be.imgn.script.internal.java.DeclaredClass;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.vm.Signature.FunctionSignature;
import be.imgn.script.internal.vm.Signature.HostArraySignature;
import be.imgn.script.internal.vm.Signature.VariableSignature;
import java.lang.constant.MethodTypeDesc;

/// An entry of a unit's symbolic linkage list (design 2.4): a VM object the unit's code uses, which installation
/// resolves in the VM the unit is installed into. The generated code loads entry `i` of the list with a dynamic
/// constant; the class bytes hold no VM-specific value, so a unit can be installed into several VMs.
public sealed interface LinkageRequest {

    /// The VM's services, used by `print`.
    record Services() implements LinkageRequest {}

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

    /// The call site of a host function, which the VM owns, or the engine for an engine's function (design 3.3).
    ///
    /// @param path the function's path
    /// @param signature its signature when the unit was compiled, which installation has checked is still current
    record GlobalFunction(String path, FunctionSignature signature) implements LinkageRequest {}

    /// The exception mapping of a Java method or constructor (milestone 3 design 7.5), which the engine creates when
    /// it is built and its VMs share. Keyed by the member as a call names it (plan amendment 10): the mappings of a
    /// member seen through a subclass include the subclass's own (amendment 36).
    ///
    /// @param seenThrough the declared class the member is seen through: the receiver's class, or the class named
    /// @param memberName the member's Java name, `<init>` for a constructor
    /// @param descriptor the member's erased descriptor
    record ExceptionMapping(DeclaredClass seenThrough, String memberName, MethodTypeDesc descriptor)
            implements LinkageRequest {}

    /// The installation's immortal value of a function of the module (milestone 6 design 2.1, 10.3): a value of
    /// the function's slot, which installation creates, one per function per installation, and whose target is
    /// the function's method with the `FunctionValue` parameter dropped.
    ///
    /// @param functionName the function's name, its identity in the module (design 1.6)
    /// @param methodName the name of the function's method in the module class
    /// @param descriptor the function's method type
    record FunctionConstant(String functionName, String methodName, MethodTypeDesc descriptor)
            implements LinkageRequest {}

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
