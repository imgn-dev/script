package be.imgn.script.internal.compiler;

import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.vm.Signature.FunctionSignature;
import be.imgn.script.internal.vm.Signature.VariableSignature;

/// An entry of a unit's symbolic linkage list (design 2.4): a VM object the unit's code uses, which installation
/// resolves in the VM the unit is installed into. The generated code loads entry `i` of the list with a dynamic
/// constant; the class bytes hold no VM-specific value, so a unit can be installed into several VMs.
public sealed interface LinkageRequest {

    /// The VM's services, used by `print`.
    record Services() implements LinkageRequest {}

    /// The VM's random generator, used by the functions of `random` (design 8).
    record Random() implements LinkageRequest {}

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

    /// The call site of a host function, which the VM owns, or the engine for an engine's function (design 3.3).
    ///
    /// @param path the function's path
    /// @param signature its signature when the unit was compiled, which installation has checked is still current
    record GlobalFunction(String path, FunctionSignature signature) implements LinkageRequest {}
}
