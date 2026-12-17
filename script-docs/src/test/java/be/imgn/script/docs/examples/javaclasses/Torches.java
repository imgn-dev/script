package be.imgn.script.docs.examples.javaclasses;

import be.imgn.script.Engine;
import be.imgn.script.Vm;
import be.imgn.script.docs.Fixture;

/// Binds three torches of [TorchKeeper] to the host array `torches`; once the block is loaded, burns them for two
/// seconds, then calls the block's `report`.
final class Torches implements Fixture {

    @Override
    public Engine engine() {
        return Bestiary.declare();
    }

    @Override
    public void prepare(Vm vm) {
        new TorchKeeper(vm);
    }

    @Override
    public void run(Vm vm) {
        vm.call("main", "burn", 2.0f);
        vm.call("main", "report");
    }
}
