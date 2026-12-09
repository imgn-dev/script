package be.imgn.script.testsuite.fixtures;

/// A declared subclass of [Entity] that implements the declared interface [Named] through [Entity#name()].
public class Hero extends Entity implements Named {

    /// Creates a hero named `name`.
    public Hero(String name) {
        super(name);
    }

    @Override
    public String tag() {
        return "hero";
    }

    /// Returns a new hero of the same name: an override of [Entity#copy()] with a more specific result.
    @Override
    public Hero copy() {
        return new Hero(name());
    }
}
