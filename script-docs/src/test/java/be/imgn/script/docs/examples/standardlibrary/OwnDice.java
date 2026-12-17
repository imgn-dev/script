package be.imgn.script.docs.examples.standardlibrary;

import be.imgn.script.Engine;
import be.imgn.script.ScriptType;
import be.imgn.script.Vm;
import be.imgn.script.docs.Fixture;
import java.util.SplittableRandom;

/// A game that brings its own generator: an engine without the built-in one, and the game's [Dice] passed to
/// scripts as the read-only variable `dice`.
final class OwnDice implements Fixture {

    static Engine diceEngine() {
        return Engine.builder().builtInRandom(false).declareClass(Dice.class).build();
    }

    static void giveDice(Vm vm, long seed) {
        vm.defineReadOnlyVariable("dice", ScriptType.of(Dice.class), new Dice(new SplittableRandom(seed)));
    }

    @Override
    public Engine engine() {
        return diceEngine();
    }

    @Override
    public void prepare(Vm vm) {
        giveDice(vm, 7);
    }
}
