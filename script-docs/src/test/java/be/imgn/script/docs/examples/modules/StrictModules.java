package be.imgn.script.docs.examples.modules;

import be.imgn.script.Engine;
import be.imgn.script.docs.Fixture;

/// An engine that keeps the whole state in the game: no module state, no `global` declarations, and the modules
/// of `generation` importing only `generation` and `balance`.
final class StrictModules implements Fixture {

    static Engine strictEngine() {
        return Engine.builder()
                .moduleState(false)
                .globalDeclarations(false)
                .restrictImports("generation", "generation", "balance")
                .build();
    }

    @Override
    public Engine engine() {
        return strictEngine();
    }
}
