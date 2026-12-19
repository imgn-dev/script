package be.imgn.script.docs.examples.javaclasses;

/// A monster's lair: a class the game keeps package-private, which scripts reach through the lookup the fixture
/// [Hideout] gives the engine. Its members are public, as scripts see only public members.
@SuppressWarnings("checkstyle:RedundantModifier")
final class Lair {

    private final String name;

    /// Creates a lair.
    public Lair(String name) {
        this.name = name;
    }

    /// Returns the lair's name.
    public String name() {
        return name;
    }

    /// Returns what the lair holds.
    public Loot plunder() {
        return new Loot(30, "silver ring");
    }
}
