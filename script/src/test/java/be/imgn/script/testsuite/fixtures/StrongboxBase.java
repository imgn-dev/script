package be.imgn.script.testsuite.fixtures;

/// The package-private superclass of [Strongbox]: its public members are inherited by a declared class, but declared
/// by a class scripts cannot see, so they are not visible. javac adds a public bridge of [#combination()] to
/// `Strongbox`, which is synthetic.
abstract class StrongboxBase {

    /// A static field of the package-private class, which Java code reaches through `Strongbox`.
    public static final int CODE = 1234;

    /// Returns `"1234"`; declared only by this package-private class.
    public String combination() {
        return String.valueOf(CODE);
    }
}
