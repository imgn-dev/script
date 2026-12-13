package be.imgn.script.internal.save;

import java.util.ArrayList;
import java.util.List;

/// The sink of `SavedVm.parse` (milestone 7 design 6.3): the decoder checks the whole file, and this sink keeps
/// only what a parsed save tells its host, the names of its modules in position order; it ignores everything else,
/// codecs included, which run when a save is restored.
final class DirectorySink implements SaveSink {

    private final List<String> moduleNames = new ArrayList<>();

    /// Returns the names of the modules, in position order.
    List<String> moduleNames() {
        return moduleNames;
    }

    @Override
    public void modules(List<SavedModule> modules) {
        for (var module : modules) {
            moduleNames.add(module.name());
        }
    }
}
