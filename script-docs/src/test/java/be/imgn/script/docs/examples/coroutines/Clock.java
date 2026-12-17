package be.imgn.script.docs.examples.coroutines;

import be.imgn.script.Engine;
import be.imgn.script.ScriptType;
import be.imgn.script.Vm;
import be.imgn.script.docs.Fixture;

/// Defines the read-only global `time`, the VM's clock in seconds, then, once the block is loaded, advances the VM
/// by one second at a time, for ten seconds, setting `time` before each tick.
final class Clock implements Fixture {

    private static final int SECONDS = 10;

    @Override
    public Engine engine() {
        return Engine.create();
    }

    @Override
    public void prepare(Vm vm) {
        vm.defineReadOnlyVariable("time", ScriptType.F32, 0.0f);
    }

    @Override
    public void run(Vm vm) {
        var time = vm.variable("time");
        for (var second = 1; second <= SECONDS; second++) {
            time.setFloat(second);
            vm.advance(1.0f);
        }
    }
}
