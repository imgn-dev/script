package be.imgn.script.docs.examples.limits;

import be.imgn.script.Engine;
import be.imgn.script.Vm;
import be.imgn.script.docs.Fixture;

/// The metered engine of [ModHost], without its listener; once the block is loaded, ends turn 1.
final class Mods implements Fixture {

    @Override
    public Engine engine() {
        return ModHost.engine();
    }

    @Override
    public void run(Vm vm) {
        vm.raise("turn.ended", 1);
    }
}
