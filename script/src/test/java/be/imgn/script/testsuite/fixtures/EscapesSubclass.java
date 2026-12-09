package be.imgn.script.testsuite.fixtures;

/// A public subclass of [Escapes] that the test engines do **not** declare: a result of this type is seen as an
/// `Escapes`, so a member that the declaration of `Escapes` hides stays hidden through it.
public final class EscapesSubclass extends Escapes<Hero> {

    @Override
    public String hidden() {
        return "hidden by the subclass";
    }
}
