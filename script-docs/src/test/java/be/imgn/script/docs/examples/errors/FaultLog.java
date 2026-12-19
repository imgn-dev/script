package be.imgn.script.docs.examples.errors;

import be.imgn.script.Diagnostic;
import be.imgn.script.ScriptFunction;
import be.imgn.script.ScriptTrap;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/// What a game keeps of the traps it receives: a line per trap, and a count per entry point.
final class FaultLog {

    private final Map<ScriptFunction, Integer> faults = new HashMap<>();
    private final List<String> log = new ArrayList<>();

    void report(ScriptTrap trap) {
        trap.entryPoint().ifPresent(entry -> faults.merge(entry, 1, Integer::sum));
        log.add(trap.entryPoint().map(Object::toString).orElse("?") + " failed in "
                + trap.function().map(ScriptFunction::name).orElse("?") + ": " + trap.getMessage());
    }

    void reportLoad(ScriptTrap trap) {
        log.add(trap.diagnostic("MOD01").map(Diagnostic::render).orElseGet(trap::render));
    }

    /// Returns the count of traps per entry point.
    Map<ScriptFunction, Integer> faults() {
        return faults;
    }

    /// Returns the lines logged, oldest first.
    List<String> log() {
        return log;
    }
}
