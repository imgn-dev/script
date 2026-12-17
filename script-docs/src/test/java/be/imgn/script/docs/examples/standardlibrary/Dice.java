package be.imgn.script.docs.examples.standardlibrary;

import java.util.random.RandomGenerator;

/// The game's own dice, which scripts reach as a declared class on an engine without the built-in generator.
public final class Dice {

    private final RandomGenerator generator;

    /// Creates dice that draw from `generator`.
    public Dice(RandomGenerator generator) {
        this.generator = generator;
    }

    /// Rolls a die of `sides` sides: a number from 1 to `sides`.
    public int roll(int sides) {
        return generator.nextInt(1, sides + 1);
    }
}
