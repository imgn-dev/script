package be.imgn.script.internal.runtime.support;

/// The index of the module whose code a global path runs (milestone 8 design ED1, plan refinement 17): one holder per
/// path, owned by its entry, which writes it with the entry's record, so that the slot of the path's value, which
/// holds it, always reads the publisher of the moment. Module indices are dense and per VM, one per installed
/// module, never given twice; [#NONE] means that no module's code runs, as for a retired path or a host function.
///
/// Used on the VM's thread only.
public final class ModuleIndex {

    /// The reserved index of no module: a retired slot's, a retired path's, a host function's and a snippet's. No
    /// module has it, so a table indexed by module never counts anything under it.
    public static final int NONE = 0;

    private int value;

    /// Creates a holder of the index `value`.
    public ModuleIndex(int value) {
        this.value = value;
    }

    /// Returns the index held.
    public int value() {
        return value;
    }

    /// Makes `newValue` the index held.
    public void set(int newValue) {
        value = newValue;
    }
}
