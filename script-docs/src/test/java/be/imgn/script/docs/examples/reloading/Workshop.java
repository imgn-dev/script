package be.imgn.script.docs.examples.reloading;

import be.imgn.script.CompilationException;
import be.imgn.script.Migration;
import be.imgn.script.Mismatch;
import be.imgn.script.Resolution;
import be.imgn.script.ScriptTrap;
import be.imgn.script.Source;
import be.imgn.script.StateMismatchException;
import be.imgn.script.Vm;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/// A game in development: it reloads a script when its file changes, and runs risky host operations as
/// transactions.
final class Workshop {

    /// Restarts the coroutines of an edited coroutine function, and refuses every other mismatch.
    static final Migration RESTART_EDITED =
            mismatch -> mismatch instanceof Mismatch.CoroutineChanged ? Resolution.reset() : Resolution.fail();

    private final List<String> log = new ArrayList<>();
    private final Vm vm;

    Workshop(Vm vm) {
        this.vm = vm;
    }

    /// Reloads the file `name`, whose text is now `text`; on any failure, the old version keeps running.
    void fileChanged(String name, String text) {
        try {
            var report = vm.reload(List.of(Source.of(name, text)), RESTART_EDITED);
            report.forEach(mismatch -> log.add("reloaded: " + mismatch.description()));
        } catch (CompilationException e) {
            e.diagnostics().forEach(diagnostic -> log.add(diagnostic.toString()));
        } catch (StateMismatchException e) {
            log.add(e.getMessage());
        } catch (ScriptTrap trap) {
            log.add("rolled back: " + trap.getMessage());
        }
    }

    /// Runs `action`, which calls into the VM; if it throws, the VM's state is as it was before it.
    boolean tryOut(Runnable action) {
        try {
            vm.transaction(action);
            return true;
        } catch (ScriptTrap trap) {
            log.add("undone: " + trap.getMessage());
            return false;
        }
    }

    List<String> log() {
        return log;
    }

    static String script(String name) {
        try (var in = Objects.requireNonNull(Workshop.class.getResourceAsStream(name), name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
