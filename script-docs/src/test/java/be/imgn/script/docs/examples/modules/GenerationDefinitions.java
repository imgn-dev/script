package be.imgn.script.docs.examples.modules;

import be.imgn.script.Engine;
import be.imgn.script.ScriptType;
import be.imgn.script.docs.Fixture;

/// An engine whose namespace `world` only the modules of `generation` see.
final class GenerationDefinitions implements Fixture {

    static Engine generationEngine() {
        return Engine.builder()
                .defineConstant("world.seed", ScriptType.I32, 1234)
                .restrictDeclaration("world", "generation")
                .build();
    }

    @Override
    public Engine engine() {
        return generationEngine();
    }
}
