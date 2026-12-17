package be.imgn.script.docs.examples.reloading;

import be.imgn.script.Engine;
import be.imgn.script.Vm;
import be.imgn.script.docs.Fixture;
import java.util.List;

/// Once the block is loaded as the module `main`, calls `begin`, advances the clock by one second, reloads the
/// module with `watch-v2.script` through [Workshop], and advances twice more.
final class NightWatch implements Fixture {

    @Override
    public Engine engine() {
        return Engine.create();
    }

    @Override
    public void run(Vm vm) {
        var workshop = new Workshop(vm);
        vm.call("main", "begin");
        vm.advance(1.0f);
        workshop.fileChanged("main.script", Workshop.script("watch-v2.script"));
        vm.advance(1.0f);
        vm.advance(1.0f);
        if (!workshop.log().equals(List.of("reloaded: coroutine 'main.patrol' was edited"))) {
            throw new IllegalStateException(workshop.log().toString());
        }
    }
}
