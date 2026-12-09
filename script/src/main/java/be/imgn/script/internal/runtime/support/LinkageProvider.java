package be.imgn.script.internal.runtime.support;

/// Implemented by the class loader of a compiled script unit: it holds the unit's linkage table, the VM-owned objects
/// the unit's code uses (`docs/design/05-02-generated-code-and-vm-state.md` 5.2).
public interface LinkageProvider {

    /// Returns entry `index` of the linkage table.
    Object linkageEntry(int index);
}
