package be.imgn.script.docs.examples.tooling;

/// A lantern the game declares, with descriptions for the reference.
public final class Lantern {

    private int oil = 10;

    /// Creates a full lantern.
    public Lantern() {}

    /// Returns the oil left.
    public int oil() {
        return oil;
    }

    /// Burns `amount` of oil.
    public void burn(int amount) {
        oil = Math.max(0, oil - amount);
    }
}
