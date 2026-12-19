package be.imgn.script.docs.examples.javaclasses;

import be.imgn.script.Engine;
import be.imgn.script.docs.Fixture;
import java.lang.invoke.MethodHandles;

/// Declares the package-private classes of the bestiary, through the lookup of this package.
final class Hideout implements Fixture {

    @Override
    public Engine engine() {
        return declare();
    }

    /// Returns the engine of the page's section on classes that are not public.
    static Engine declare() {
        return Engine.builder()
                .lookup(MethodHandles.lookup())
                .declareClass(Lair.class)
                .declareStruct(Loot.class)
                .build();
    }
}
