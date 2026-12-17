package be.imgn.script.docs.examples.embedding;

import be.imgn.script.Engine;
import be.imgn.script.ScriptTrap;
import be.imgn.script.Source;
import be.imgn.script.Vm;
import java.util.ArrayList;
import java.util.List;

/// A host that advances in fixed steps: its engine's clock counts 60 ticks per second, and each frame runs one tick.
final class FixedStepHost {

    private final List<String> console = new ArrayList<>();
    private final List<ScriptTrap> traps = new ArrayList<>();
    private final Vm vm;

    FixedStepHost() {
        Engine engine = Engine.builder().ticksPerSecond(60).build();
        vm = engine.newVm(console::add);
    }

    /// Loads `script` as the module `m`.
    void load(String script) {
        vm.load(Source.of("m.script", script));
    }

    /// Runs one fixed step.
    void frame() {
        try {
            vm.advanceTick();
        } catch (ScriptTrap trap) {
            traps.add(trap);
        }
    }

    /// Returns the number of ticks the VM has run.
    long ticks() {
        return vm.ticks();
    }

    List<String> console() {
        return console;
    }

    List<ScriptTrap> traps() {
        return traps;
    }
}
