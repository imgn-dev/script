package be.imgn.script.testsuite.fixtures;

/// A record whose compact constructor rejects negative values, declared as the struct `Strict` by the standard
/// engine (milestone 4 design 13.1): the host code that a record crossing into Java runs may throw.
///
/// @param value a value, not negative
public record Strict(int value) {

    /// Checks the value.
    ///
    /// @throws IllegalArgumentException if `value` is negative
    public Strict {
        if (value < 0) {
            throw new IllegalArgumentException("negative value: " + value);
        }
    }
}
