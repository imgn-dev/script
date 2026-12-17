package be.imgn.script.docs.examples.index;

import be.imgn.script.Engine;
import be.imgn.script.Source;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/// The smallest host: it loads `hello.script` and calls the function it exports.
final class FirstHost {

    private FirstHost() {}

    /// Runs the script of the directory `scripts`, and returns what it printed.
    static List<String> run(Path scripts) throws IOException {
        var engine = Engine.create();
        var printed = new ArrayList<String>();
        var vm = engine.newVm(printed::add);

        var file = scripts.resolve("hello.script");
        vm.load(Source.of(file.getFileName().toString(), Files.readString(file)));
        vm.call("hello", "greet", "Oksana");
        // printed holds "Hello, world!" and "Hello, Oksana!"
        return printed;
    }
}
