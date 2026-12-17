package be.imgn.script.docs.examples.events;

import be.imgn.script.Engine;
import be.imgn.script.Vm;
import be.imgn.script.docs.Fixture;

/// Declares the events of [GameEvents], and raises from the host, once the block is loaded, the player entering the
/// hills, then two wolves and a bear killed.
final class Hunt implements Fixture {

    @Override
    public Engine engine() {
        return GameEvents.declare();
    }

    @Override
    public void run(Vm vm) {
        vm.raise("player.enteredArea", "the hills");
        vm.raise("enemyKilled", "wolf", 12);
        vm.raise("enemyKilled", "wolf", 12);
        vm.raise("enemyKilled", "bear", 40);
    }
}
