package be.imgn.script.docs.examples.checks;

/// A Java class that the fixture [Heroes] declares to scripts.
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
