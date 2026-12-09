package be.imgn.script.examples.dialogue;

import be.imgn.script.VmRandom;
import java.util.regex.Pattern;

/// Dice notation as players write it: `NdS` rolls `N` dice of `S` sides each and adds them up (`1d20`, `3d6`).
final class Dice {

    /// At most 99 dice of at most 999 sides, so that no total overflows an `int`.
    private static final Pattern NOTATION = Pattern.compile("([1-9][0-9]?)d([1-9][0-9]{0,2})");

    private Dice() {}

    /// Rolls the dice written in `notation`, drawing from the VM's generator: the rolls are then part of the VM's
    /// deterministic sequence, which the same seed replays exactly.
    ///
    /// @throws IllegalArgumentException if `notation` is not dice notation; a script that called `roll` traps
    static int roll(VmRandom random, String notation) {
        var matcher = NOTATION.matcher(notation);
        if (!matcher.matches()) {
            throw new IllegalArgumentException("'" + notation + "' is not dice notation such as 1d20 or 3d6");
        }
        var diceCount = Integer.parseInt(matcher.group(1));
        var sides = Integer.parseInt(matcher.group(2));
        var total = 0;
        for (var die = 0; die < diceCount; die++) {
            total += random.rangeI32(1, sides);
        }
        return total;
    }
}
