package be.imgn.script.docs.examples.javaclasses;

import java.util.ArrayList;
import java.util.List;

/// The world the scripts see through the global `world`.
public final class World {

    private final List<Monster> monsters = new ArrayList<>();
    private Stats heroStats = new Stats(30, 10);
    private Position heroPosition = new Position(0.0f, 0.0f, 0.0f);

    /// Adds `monster` to the world, and returns it.
    public Monster spawn(Monster monster) {
        monsters.add(monster);
        return monster;
    }

    /// Returns the monsters of the world, a Java list.
    public List<Monster> monsters() {
        return monsters;
    }

    /// Returns how many monsters the world holds.
    public int monsterCount() {
        return monsters.size();
    }

    /// Returns the monster at `index`.
    public Monster monster(int index) {
        return monsters.get(index);
    }

    /// Returns the hero's statistics.
    public Stats heroStats() {
        return heroStats;
    }

    /// Sets the hero's statistics.
    public void setHeroStats(Stats stats) {
        heroStats = stats;
    }

    /// Moves the hero to `position`.
    public void moveHero(Position position) {
        heroPosition = position;
    }

    /// Returns the hero's position.
    public Position heroPosition() {
        return heroPosition;
    }
}
