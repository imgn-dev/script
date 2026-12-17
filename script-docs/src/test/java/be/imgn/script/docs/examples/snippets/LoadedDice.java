package be.imgn.script.docs.examples.snippets;

import be.imgn.script.Engine;
import be.imgn.script.Vm;
import be.imgn.script.docs.Fixture;

/// Defines the globals of [Dialogue] and lets the block's module, `main`, replace `roll`; once the block is
/// loaded, rolls through a snippet.
final class LoadedDice implements Fixture {

    @Override
    public Engine engine() {
        return Engine.create();
    }

    @Override
    public void prepare(Vm vm) {
        Dialogue.define(vm);
        vm.permitReplacement("roll", "main");
    }

    @Override
    public void run(Vm vm) {
        vm.evaluate("print(\"a snippet rolls ${roll(20)}\");");
    }
}
