package be.imgn.script.docs.examples.reloading;

import be.imgn.script.Engine;
import be.imgn.script.ScriptType;
import be.imgn.script.Vm;
import be.imgn.script.docs.Fixture;

/// Declares the event `market.opened(string)`; once the block is loaded, calls `begin` of its module `stall`, then
/// raises the event and advances the clock by one second, before, while and after the module is disabled; last,
/// disables `stall` again and calls `bargain` of its module `town`.
final class Quarantine implements Fixture {

    @Override
    public Engine engine() {
        return Engine.builder().declareEvent("market.opened", ScriptType.STRING).build();
    }

    @Override
    public void run(Vm vm) {
        vm.call("stall", "begin");
        vm.raise("market.opened", "Monday");
        vm.advance(1.0f);
        vm.disableModule("stall");
        vm.raise("market.opened", "Tuesday");
        vm.advance(1.0f);
        vm.enableModule("stall");
        vm.raise("market.opened", "Wednesday");
        vm.advance(1.0f);
        vm.disableModule("stall");
        vm.call("town", "bargain");
    }
}
