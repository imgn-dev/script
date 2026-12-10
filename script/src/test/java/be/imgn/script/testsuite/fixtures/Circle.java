package be.imgn.script.testsuite.fixtures;

/// A [Shape] of a given size.
public final class Circle implements Shape {

    private final int size;

    /// Creates a circle of size `size`.
    public Circle(int size) {
        this.size = size;
    }

    /// Returns the size.
    public int size() {
        return size;
    }
}
