package be.imgn.script.docs.examples.checks;

import be.imgn.script.Engine;
import be.imgn.script.ScriptType;
import be.imgn.script.Vm;
import be.imgn.script.docs.Fixture;

/// Declares [Hero], and defines the read-only global `hero`.
final class Heroes implements Fixture {

    @Override
    public Engine engine() {
        return Engine.builder().declareClass(Hero.class).build();
    }

    @Override
    public void prepare(Vm vm) {
        vm.defineReadOnlyVariable("hero", ScriptType.of(Hero.class), new Hero("Aria"));
    }
}
