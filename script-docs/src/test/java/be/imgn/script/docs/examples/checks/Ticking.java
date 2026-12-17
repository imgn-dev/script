package be.imgn.script.docs.examples.checks;

import be.imgn.script.Engine;
import be.imgn.script.Vm;
import be.imgn.script.docs.Fixture;

/// Calls the exported function `tick` of the module `main` twice, once the block is loaded.
final class Ticking implements Fixture {

    @Override
    public Engine engine() {
        return Engine.create();
    }

    @Override
    public void run(Vm vm) {
        vm.call("main", "tick");
        vm.call("main", "tick");
    }
}
