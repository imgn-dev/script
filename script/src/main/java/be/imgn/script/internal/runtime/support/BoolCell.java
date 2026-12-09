package be.imgn.script.internal.runtime.support;

/// The storage of a module variable of type `bool` (design 2.3): the VM creates one per variable when it installs
/// the module, and the generated code loads it as a linkage entry. It starts with `false`, which no script can
/// observe.
public final class BoolCell {

    private boolean value;

    public boolean get() {
        return value;
    }

    public void set(boolean value) {
        this.value = value;
    }
}
