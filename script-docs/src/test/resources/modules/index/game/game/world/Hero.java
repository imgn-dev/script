package game.world;

/// A class the host declares to scripts, in a package the module exports.
public final class Hero {

    private final String name;

    /// Creates a hero.
    public Hero(String name) {
        this.name = name;
    }

    /// Returns the hero's name.
    public String name() {
        return name;
    }
}
