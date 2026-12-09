package be.imgn.script.testsuite.fixtures;

/// A declared abstract class with a public constructor, which scripts cannot call, and a package-private superclass,
/// [StrongboxBase], whose public members are not visible.
public abstract class Strongbox extends StrongboxBase {

    /// Creates a strongbox: public, so that a subclass of another package can call it, but not visible to scripts,
    /// since the class is abstract.
    public Strongbox() {}

    /// Returns a strongbox holding `gold`.
    public static Strongbox locked() {
        return new Strongbox() {
            @Override
            public String contents() {
                return "gold";
            }
        };
    }

    /// Returns what the strongbox holds.
    public abstract String contents();
}
