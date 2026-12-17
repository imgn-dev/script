package be.imgn.script.docs.examples.questions;

import be.imgn.script.Engine;
import be.imgn.script.Source;
import be.imgn.script.Vm;
import java.util.ArrayList;
import java.util.List;

/// A replay: the same scripts, the same seed and the same inputs give the same game.
final class Replay {

    private Replay() {}

    /// Starts a VM whose random generator starts from `seed`.
    static Vm start(Engine engine, List<Source> scripts, long seed) {
        var vm = engine.newVm(line -> {});
        vm.random().seed(seed);
        vm.loadAll(scripts);
        return vm;
    }

    /// Rolls the dice of `rounds` rounds.
    static List<Object> rolls(Vm vm, int rounds) {
        var rolls = new ArrayList<Object>();
        for (var round = 0; round < rounds; round++) {
            rolls.add(vm.call("dice", "roll"));
        }
        return rolls;
    }
}
