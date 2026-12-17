package be.imgn.script.docs.examples.embedding;

import be.imgn.script.Engine;
import be.imgn.script.ScriptType;
import be.imgn.script.Vm;
import be.imgn.script.docs.Fixture;
import java.util.function.IntUnaryOperator;

/// The engine and globals of [ShopHost], without its modules.
final class Globals implements Fixture {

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
    }
}
