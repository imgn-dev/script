package be.imgn.script.docs.examples.javaclasses;

/// A monster that breathes fire.
public final class Dragon extends Monster {

    /// Creates a dragon.
    public Dragon(String name) {
        super(name, 300);
    }

    /// Returns the damage of the dragon's breath.
    public int breath() {
        return 40;
    }
}
