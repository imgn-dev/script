package be.imgn.script.docs.examples.javaclasses;

import org.jspecify.annotations.Nullable;

/// A monster: a Java class the host declares to scripts as it is.
public class Monster implements Entity {

    private final String name;
    private int health;
    private @Nullable Monster leader;

    /// Creates a monster.
    public Monster(String name, int health) {
        this.name = name;
        this.health = health;
    }

    @Override
    public String name() {
        return name;
    }

    /// Returns the monster's health.
    public int health() {
        return health;
    }

    /// Takes `damage` points of health.
    public void hit(int damage) {
        health = Math.max(health - damage, 0);
    }

    /// Returns the monster that leads this one, if any.
    public @Nullable Monster leader() {
        return leader;
    }

    /// Makes `monster` the leader of this one.
    public void follow(Monster monster) {
        leader = monster;
    }
}
