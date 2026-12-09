package be.imgn.script.examples.dialogue;

/// The script function `roll(dice: string) -> i32`, which the host implements in Java.
///
/// A host function is defined through a functional interface whose method's types are script types: here `String`
/// is `string` and `int` is `i32`. The interface must be public, because the VM implements calls to it from
/// generated code.
@FunctionalInterface
public interface Roll {

    /// Rolls the dice written in `dice`, such as `1d20`, and returns their total.
    ///
    /// @param dice the dice to roll, in dice notation
    /// @return the total of the dice
    int roll(String dice);
}
