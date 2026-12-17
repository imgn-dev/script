package be.imgn.script.docs.examples.hostevents;

import be.imgn.script.Engine;
import be.imgn.script.Vm;
import be.imgn.script.docs.Fixture;

/// Sets the listener of [Combat#forgiveTraps()], then, once the block is loaded, completes five quests.
final class Forgiving implements Fixture {

    @Override
    public Engine engine() {
        return Combat.engine();
    }

    @Override
    public void run(Vm vm) {
        var combat = new Combat(vm);
        combat.forgiveTraps();
        for (var quest : new String[] {"Wolf hunt", "Lost ring", "Old mill", "Bandit camp", "Dark tower"}) {
            combat.complete(quest, 10);
        }
    }
}
