package be.imgn.script.docs.examples.saving;

import be.imgn.script.Engine;
import be.imgn.script.Vm;
import be.imgn.script.docs.Fixture;

/// The engine of [Campaign]; once the block is loaded, recruits Oksana and Dmytro, sets out, and advances the clock
/// by four seconds.
final class Camp implements Fixture {

    @Override
    public Engine engine() {
        return Campaign.engine();
    }

    @Override
    public void run(Vm vm) {
        vm.call("main", "recruit", "Oksana");
        vm.call("main", "recruit", "Dmytro");
        vm.call("main", "setOut");
        vm.advance(4.0f);
    }
}
