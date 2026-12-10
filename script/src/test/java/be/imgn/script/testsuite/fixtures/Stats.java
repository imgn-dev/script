package be.imgn.script.testsuite.fixtures;

/// The statistics of a character, declared as the struct `Stats` by the standard engine (milestone 4 design 13.1).
///
/// @param hp the hit points
/// @param mana the mana points
public record Stats(int hp, int mana) {}
