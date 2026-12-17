package be.imgn.script.docs.examples.javaclasses;

import be.imgn.script.Engine;
import be.imgn.script.ScriptType;
import be.imgn.script.Vm;
import be.imgn.script.docs.Fixture;

/// Declares the bestiary's classes, records and host array, and defines the read-only global `world`.
final class Bestiary implements Fixture {

    @Override
    public Engine engine() {
        return declare();
    }

    @Override
    public void prepare(Vm vm) {
        vm.defineReadOnlyVariable("world", ScriptType.of(World.class), new World());
    }

    /// Returns the engine of the page.
    static Engine declare() {
        return Engine.builder()
                .declareClass(Entity.class)
                .declareClass(Monster.class)
                .declareClass(Dragon.class)
                .declareClass(Element.class)
                .declareClass(Spellbook.class, book -> book.mapException("element", UnknownSpellException.class))
                .declareClass(World.class)
                .declareStruct(Stats.class)
                .mapRecord(Position.class, "vec3")
                .declareStruct(Torch.class)
                .declareHostArray("torches", ScriptType.of(Torch.class))
                .build();
    }
}
