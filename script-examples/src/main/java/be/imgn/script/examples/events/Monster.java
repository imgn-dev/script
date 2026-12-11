package be.imgn.script.examples.events;

/// A monster of the dungeon. Scripts see its public members; only the host, in this package, deals it damage.
public final class Monster {

    private final String name;
    private final int armor;
    private int health;

    /// Creates a monster.
    ///
    /// @param name its name
    /// @param armor how much of each blow its armor stops
    /// @param health how much damage it takes to die
    public Monster(String name, int armor, int health) {
        this.name = name;
        this.armor = armor;
        this.health = health;
    }

    /// {@return the monster's name}
    public String name() {
        return name;
    }

    /// {@return how much of each blow the monster's armor stops}
    public int armor() {
        return armor;
    }

    /// {@return how much more damage the monster takes before it dies}
    public int health() {
        return health;
    }

    /// {@return whether the monster is dead}
    public boolean isDead() {
        return health <= 0;
    }

    /// Takes `damage` from the monster's health.
    void takeDamage(int damage) {
        health -= damage;
    }
}
