package be.imgn.script.testsuite.fixtures;

/// A Java enum two of whose constants scripts cannot write: `on` is a keyword, and `HELD$DOWN` has a `$`.
public enum Lever {
    UP,
    DOWN,
    on,
    HELD$DOWN;

    /// Returns the constant that scripts cannot write because its name has a `$`.
    public static Lever held() {
        return HELD$DOWN;
    }
}
