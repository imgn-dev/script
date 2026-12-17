package be.imgn.script.docs.examples.limits;

import be.imgn.script.Engine;
import be.imgn.script.Vm;
import be.imgn.script.docs.Fixture;

/// The metered engine of [ModHost], with its listener; once the block is loaded, ends three turns.
final class Judged implements Fixture {

    @Override
    public Engine engine() {
        return ModHost.engine();
    }

    @Override
    public void run(Vm vm) {
        var host = new ModHost(vm);
        for (var turn = 1; turn <= 3; turn++) {
            host.endTurn(turn);
        }
    }
}
