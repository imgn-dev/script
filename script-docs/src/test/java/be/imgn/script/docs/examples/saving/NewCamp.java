package be.imgn.script.docs.examples.saving;

import be.imgn.script.Engine;
import be.imgn.script.Vm;
import be.imgn.script.docs.Fixture;

/// The engine of [Campaign]; once the block is loaded, recruits Iryna, sets out, and reports.
final class NewCamp implements Fixture {

    @Override
    public Engine engine() {
        return Campaign.engine();
    }

    @Override
    public void run(Vm vm) {
        vm.call("main", "recruit", "Iryna");
        vm.call("main", "setOut");
        vm.call("main", "report");
    }
}
