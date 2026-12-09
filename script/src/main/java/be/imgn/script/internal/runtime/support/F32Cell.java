package be.imgn.script.internal.runtime.support;

/// The storage of a module variable of type `f32` (design 2.3): the VM creates one per variable when it installs
/// the module, and the generated code loads it as a linkage entry. It starts with `0.0`, which no script can
/// observe.
public final class F32Cell {

    private float value;

    public float get() {
        return value;
    }

    public void set(float value) {
        this.value = value;
    }
}
