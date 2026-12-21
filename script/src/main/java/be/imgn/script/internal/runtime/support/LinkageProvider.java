package be.imgn.script.internal.runtime.support;

import java.lang.invoke.CallSite;
import java.lang.invoke.MethodHandle;

/// Implemented by the class loader of a compiled script unit: it holds the unit's linkage table, the VM-owned objects
/// the unit's code uses (`docs/design/05-02-generated-code-and-vm-state.md` 5.2), and the call sites of its own
/// that its call instructions link to (`docs/design/05-20-allocation-and-preparation.md` 5.20.4).
public interface LinkageProvider {

    /// Returns entry `index` of the linkage table.
    Object linkageEntry(int index);

    /// Returns a new call site of the unit whose target is `target`: a mutable call site that the unit's linking
    /// points at an empty handle while it runs, so that a call instruction can be linked to it without calling
    /// `target`, and whose target is `target` otherwise.
    CallSite ownCallSite(MethodHandle target);
}
