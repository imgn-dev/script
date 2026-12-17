package be.imgn.script.docs.examples.performance;

import be.imgn.script.Source;
import be.imgn.script.Vm;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/// A game loop that calls its scripts through a handle it takes once, at load time.
final class Swarm {

    private final Update update;

    Swarm(Vm vm) {
        vm.load(Source.of("swarm.script", script("swarm.script")));
        vm.call("swarm", "spawn", 100);
        update = vm.function("swarm", "update", Update.class);
        vm.prepare();
    }

    /// Runs the scripts of one frame.
    void frame(float dt) {
        update.update(dt);
    }

    private static String script(String name) {
        try (var in = Objects.requireNonNull(Swarm.class.getResourceAsStream(name), name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
