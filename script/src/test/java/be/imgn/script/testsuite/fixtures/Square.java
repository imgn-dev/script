package be.imgn.script.testsuite.fixtures;

/// A [Shape] of a given size.
public final class Square implements Shape {

    private final int size;

    /// Creates a square of size `size`.
    public Square(int size) {
        this.size = size;
    }

    /// Returns the size.
    public int size() {
        return size;
    }
}
