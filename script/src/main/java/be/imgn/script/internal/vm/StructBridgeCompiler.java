package be.imgn.script.internal.vm;

import be.imgn.script.internal.vm.Signature.VariableSignature;
import java.util.List;

/// Compiles the bridge unit of a global variable of a struct type (milestone 4 design 8.3); the VM's runtime
/// implements it, so that [GlobalState] never sees the runtime package.
@FunctionalInterface
public interface StructBridgeCompiler {

    /// Compiles, defines and links the bridge unit of the variable `path` of signature `signature`, whose cells are
    /// `cells`, one per scalar of its type's layout, in layout order.
    StructBridge compile(String path, VariableSignature signature, List<Object> cells);
}
