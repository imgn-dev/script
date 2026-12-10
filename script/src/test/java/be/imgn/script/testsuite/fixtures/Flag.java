package be.imgn.script.testsuite.fixtures;

/// A [Marker] with a label.
public final class Flag implements Marker {

    private final String label;

    /// Creates a flag labelled `label`.
    public Flag(String label) {
        this.label = label;
    }

    /// Returns the label.
    public String label() {
        return label;
    }
}
