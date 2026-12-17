package be.imgn.script.docs.examples.limits;

import be.imgn.script.Engine;
import be.imgn.script.docs.Fixture;

/// The metered engine of [ModHost].
final class Metered implements Fixture {

    @Override
    public Engine engine() {
        return ModHost.engine();
    }
}
