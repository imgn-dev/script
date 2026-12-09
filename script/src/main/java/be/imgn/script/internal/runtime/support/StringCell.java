package be.imgn.script.internal.runtime.support;

/// The storage of a module variable of type `string` (design 2.3): the VM creates one per variable when it installs
/// the module, and the generated code loads it as a linkage entry. It starts with the empty string, which no script can
/// observe.
public final class StringCell {

    private String value = "";

    public String get() {
        return value;
    }

    public void set(String value) {
        this.value = value;
    }
}
