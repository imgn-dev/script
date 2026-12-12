package be.imgn.script.examples.saves;

/// The script function `party.fight`, which the host calls for each turn's monster.
@FunctionalInterface
public interface Encounter {

    /// The party fights `monster`.
    ///
    /// @param monster the monster
    void fight(Monster monster);
}
