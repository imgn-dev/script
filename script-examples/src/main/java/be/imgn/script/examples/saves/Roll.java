package be.imgn.script.examples.saves;

/// The host function `dice.roll`, which scripts call to roll a die.
@FunctionalInterface
public interface Roll {

    /// Rolls a die of `sides` sides.
    ///
    /// @param sides the number of sides, at least 1
    /// @return the roll, from 1 to `sides`
    int roll(int sides);
}
