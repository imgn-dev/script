package be.imgn.script.docs.examples.content;

/// The interface through which the game calls the function `dropRate` of a monster module.
public interface DropRate {

    /// Returns how often a monster of level `level` drops loot, in percent.
    int dropRate(int level);
}
