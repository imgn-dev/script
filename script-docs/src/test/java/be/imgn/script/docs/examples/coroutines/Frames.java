package be.imgn.script.docs.examples.coroutines;

import be.imgn.script.Engine;
import be.imgn.script.ScriptType;
import be.imgn.script.Vm;
import be.imgn.script.docs.Fixture;

/// An engine whose clock counts 60 ticks per second, and the read-only global `frame`, the number of ticks run;
/// once the block is loaded, runs 120 ticks one at a time, setting `frame` before each.
final class Frames implements Fixture {

    private static final int TICKS_PER_SECOND = 60;

    private static final int TICKS = 120;

    @Override
    public Engine engine() {
        return Engine.builder().ticksPerSecond(TICKS_PER_SECOND).build();
    }

    @Override
    public void prepare(Vm vm) {
        vm.defineReadOnlyVariable("frame", ScriptType.I32, 0);
    }

    @Override
    public void run(Vm vm) {
        var frame = vm.variable("frame");
        for (var tick = 1; tick <= TICKS; tick++) {
            frame.setInt(tick);
            vm.advanceTick();
        }
    }
}
