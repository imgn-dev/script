package be.imgn.script.examples.saves;

/// A monster of the host's bestiary. Scripts hold monsters in their state, and a save writes each by its id
/// ([MonsterCodec]): the host's world owns the monsters, and finds them again by id when a save is restored.
public final class Monster {

    private final int id;
    private final String name;
    private final String kind;
    private final int defense;
    private final int strength;

    /// Creates a monster.
    ///
    /// @param id its id in the bestiary
    /// @param name its name
    /// @param kind its kind, which the quests hunt
    /// @param defense the roll that slays it
    /// @param strength the damage it deals
    public Monster(int id, String name, String kind, int defense, int strength) {
        this.id = id;
        this.name = name;
        this.kind = kind;
        this.defense = defense;
        this.strength = strength;
    }

    /// {@return the monster's id in the bestiary}
    public int id() {
        return id;
    }

    /// {@return the monster's name}
    public String name() {
        return name;
    }

    /// {@return the monster's kind}
    public String kind() {
        return kind;
    }

    /// {@return the roll that slays the monster}
    public int defense() {
        return defense;
    }

    /// {@return the damage the monster deals}
    public int strength() {
        return strength;
    }
}
