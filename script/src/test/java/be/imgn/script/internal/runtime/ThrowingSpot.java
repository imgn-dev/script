package be.imgn.script.internal.runtime;

/// A record whose accessor `x` throws for a negative `x`, so that [ScriptStacksTest] raises a trap inside the host
/// bridge of an exported function taking it (milestone 4 design 8.3).
///
/// @param x the first coordinate, which must not be negative when it is read
/// @param y the second coordinate
public record ThrowingSpot(float x, float y) {

    /// Returns the first coordinate.
    ///
    /// @throws IllegalStateException if it is negative
    @Override
    public float x() {
        if (x < 0) {
            throw new IllegalStateException("negative x");
        }
        return x;
    }
}
