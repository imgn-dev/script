package be.imgn.script.testsuite.fixtures;

/// A [Shape] of a given size. The standard engine does not declare it: a file declares it with
/// `// setup: class Triangle`.
public final class Triangle implements Shape {

    private final int size;

    /// Creates a triangle of size `size`.
    public Triangle(int size) {
        this.size = size;
    }

    /// Returns the size.
    public int size() {
        return size;
    }
}
