package be.imgn.script.docs.examples.hostevents;

import be.imgn.script.Engine;
import be.imgn.script.Vm;
import be.imgn.script.docs.Fixture;

/// Once the block is loaded, strikes Oksana for 12, then completes the quest `Wolf hunt`.
final class Battle implements Fixture {

    @Override
    public Engine engine() {
        return Combat.engine();
    }

    @Override
    public void run(Vm vm) {
        var combat = new Combat(vm);
        combat.strike("Oksana", 12);
        combat.complete("Wolf hunt", 50);
    }
}
