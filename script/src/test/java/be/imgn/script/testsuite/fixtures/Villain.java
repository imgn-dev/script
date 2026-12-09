package be.imgn.script.testsuite.fixtures;

/// A declared class that implements [Named] and whose only common superclass with [Entity] and [Hero] is the
/// undeclared [BaseObject]: where a script merges a hero and a villain, the JVM's real common superclass is a class
/// that scripts cannot name (milestone 3 design 8.1).
public final class Villain extends BaseObject implements Named {

    private final String name;

    /// Creates a villain named `name`.
    public Villain(String name) {
        this.name = name;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public String tag() {
        return "villain";
    }

    /// Returns the villain's lair, of a class scripts cannot access and without a declared supertype, which they
    /// see as an opaque `Object`.
    public Lair lair() {
        return new Lair(name);
    }
}
