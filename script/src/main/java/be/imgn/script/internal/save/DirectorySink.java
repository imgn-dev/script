package be.imgn.script.internal.save;

import java.util.ArrayList;
import java.util.List;

/// The sink of `SavedVm.parse` (milestone 7 design 6.3): the decoder checks the whole file, and this sink keeps
/// only what a parsed save tells its host, the names of its modules in position order, and whether it holds the
/// generator's state, which a restore checks against its engine; it ignores everything else, codecs included, which
/// run when a save is restored.
final class DirectorySink implements SaveSink {

    private final List<String> moduleNames = new ArrayList<>();
    private boolean holdsGenerator;
    private int generatorOffset;

    /// Returns the names of the modules, in position order.
    List<String> moduleNames() {
        return moduleNames;
    }

    /// Returns whether the save holds the generator's state.
    boolean holdsGenerator() {
        return holdsGenerator;
    }

    /// Returns the offset of the content of the save's `GENERATOR` section.
    int generatorOffset() {
        return generatorOffset;
    }

    @Override
    public void generatorSection(int offset, boolean holdsState) {
        generatorOffset = offset;
        holdsGenerator = holdsState;
    }

    @Override
    public void modules(List<SavedModule> modules) {
        for (var module : modules) {
            moduleNames.add(module.name());
        }
    }
}
