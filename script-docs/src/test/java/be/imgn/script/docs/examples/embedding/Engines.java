package be.imgn.script.docs.examples.embedding;

import be.imgn.script.Engine;
import be.imgn.script.docs.Fixture;

/// The engine of [ShopHost], for the blocks that use its constant and function.
final class Engines implements Fixture {

    @Override
    public Engine engine() {
        return ShopHost.engine();
    }
}
