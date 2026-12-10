package be.imgn.script.testsuite.fixtures;

/// A sealed class that is not abstract (milestone 4 design 13.1): a token is either a plain token, an instance of
/// this class itself, or a [Coin].
public sealed class Token permits Coin {

    private final int value;

    /// Creates a token worth `value`.
    public Token(int value) {
        this.value = value;
    }

    /// Returns what the token is worth.
    public int value() {
        return value;
    }
}
