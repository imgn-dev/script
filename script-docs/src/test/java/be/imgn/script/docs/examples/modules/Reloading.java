package be.imgn.script.docs.examples.modules;

import be.imgn.script.Engine;
import be.imgn.script.Source;
import be.imgn.script.Vm;
import be.imgn.script.docs.Fixture;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;

/// Calls the exported function `visit` of the module `main` twice, reloads the module with the new version of
/// `tavern.script`, then calls `visit` once more.
final class Reloading implements Fixture {

    @Override
    public Engine engine() {
        return Engine.create();
    }

    @Override
    public void run(Vm vm) {
        vm.call("main", "visit");
        vm.call("main", "visit");
        vm.reload(List.of(Source.of("main.script", newVersion())));
        vm.call("main", "visit");
    }

    private static String newVersion() {
        try (var in = Objects.requireNonNull(Reloading.class.getResourceAsStream("tavern.script"))) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
