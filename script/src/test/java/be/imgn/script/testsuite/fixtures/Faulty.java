package be.imgn.script.testsuite.fixtures;

/// A record whose accessor throws, declared as the struct `Faulty` by the standard engine (milestone 4 design 8.2):
/// the host code that reading a record from Java runs may throw.
///
/// @param value a value, which its accessor never gives
public record Faulty(int value) {

    /// Throws instead of giving the value.
    ///
    /// @throws IllegalStateException always
    @Override
    public int value() {
        throw new IllegalStateException("a faulty accessor");
    }
}
