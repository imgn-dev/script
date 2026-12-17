package be.imgn.script.docs.examples.embedding;

import be.imgn.script.Engine;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.Vm;
import be.imgn.script.docs.Fixture;
import java.util.function.IntUnaryOperator;

/// The engine and globals of [ShopHost], with the module `prices` loaded; once the block is loaded as the module
/// `main`, buys a rope and a lantern, sends the cart, and advances the clock by one second three times.
final class Shop implements Fixture {

    @Override
    public Engine engine() {
        return ShopHost.engine();
    }

    @Override
    public void prepare(Vm vm) {
        vm.defineVariable("party.gold", ScriptType.I32, 30);
        vm.defineReadOnlyVariable("world.hour", ScriptType.I32, 8);
        vm.defineFunction(
                "dice.roll", IntUnaryOperator.class, sides -> vm.random().rangeI32(1, sides));
        vm.load(Source.of("prices.script", ShopHost.script("prices.script")));
    }

    @Override
    public void run(Vm vm) {
        vm.call("main", "buy", "rope");
        vm.call("main", "buy", "lantern");
        vm.call("main", "sendCart");
        for (var second = 0; second < 3; second++) {
            vm.advance(1.0f);
        }
    }
}
