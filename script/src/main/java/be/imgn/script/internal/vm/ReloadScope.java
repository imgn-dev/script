package be.imgn.script.internal.vm;

import be.imgn.script.internal.java.JavaClasses;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// The definitions a reload batch compiles and is checked against (milestone 7 design HR1, HR4): the definitions
/// without the interfaces of the modules the batch replaces, nor the paths they published, so that a replacement
/// never compiles against the version it replaces. A function a replaced module took over from its definer
/// (milestone 6 design 7.3) is that definer's again, and the replaced module keeps its permission to replace it,
/// which it used: its new version replaces it again. A path a replaced module published is free, even where
/// another module replaced its function: its new version publishes it again. Immutable over an immutable
/// snapshot; over a VM's live definitions, used on the VM's thread for one check.
public final class ReloadScope implements GlobalScope {

    private final GlobalScope definitions;

    /// The modules the batch replaces. Looked up only.
    private final Set<String> replaced;

    public ReloadScope(GlobalScope definitions, Set<String> replaced) {
        this.definitions = definitions;
        this.replaced = Set.copyOf(replaced);
    }

    @Override
    public @Nullable DefinitionRecord lookup(String path) {
        var record = definitions.lookup(path);
        if (record == null || isReplaced(record.first().module())) {
            return null;
        }
        while (isReplaced(record.module())) {
            record = Objects.requireNonNull(record.previous(), "a replaced function's previous record");
        }
        return record;
    }

    private boolean isReplaced(@Nullable String module) {
        return module != null && replaced.contains(module);
    }

    @Override
    public boolean isNamespace(String path) {
        return definitions.isNamespace(path);
    }

    @Override
    public List<DefinitionRecord> definitions() {
        var kept = new ArrayList<DefinitionRecord>();
        for (var record : definitions.definitions()) {
            var visible = lookup(record.path());
            if (visible != null) {
                kept.add(visible);
            }
        }
        return kept;
    }

    @Override
    public @Nullable ModuleInterface moduleInterface(String moduleName) {
        return replaced.contains(moduleName) ? null : definitions.moduleInterface(moduleName);
    }

    @Override
    public List<ModuleInterface> moduleInterfaces() {
        var kept = new ArrayList<ModuleInterface>();
        for (var moduleInterface : definitions.moduleInterfaces()) {
            if (!replaced.contains(moduleInterface.moduleName())) {
                kept.add(moduleInterface);
            }
        }
        return kept;
    }

    /// Returns the module the host permits to replace the function at `path`, or else the last replaced module
    /// that took it over: its new version replaces it again.
    @Override
    public @Nullable String replacementPermission(String path) {
        var permitted = definitions.replacementPermission(path);
        if (permitted != null) {
            return permitted;
        }
        for (var record = definitions.lookup(path); record != null; record = record.previous()) {
            if (record.previous() != null && isReplaced(record.module())) {
                return record.module();
            }
        }
        return null;
    }

    @Override
    public @Nullable String unorderedPublisher(String path) {
        return definitions.unorderedPublisher(path);
    }

    @Override
    public @Nullable String otherPublisherInBatch(String path, String moduleName) {
        return definitions.otherPublisherInBatch(path, moduleName);
    }

    @Override
    public JavaClasses javaClasses() {
        return definitions.javaClasses();
    }

    @Override
    public EngineEvents events() {
        return definitions.events();
    }

    @Override
    public boolean builtInRandom() {
        return definitions.builtInRandom();
    }

    @Override
    public int ticksPerSecond() {
        return definitions.ticksPerSecond();
    }

    @Override
    public @Nullable HostDescription description(String path) {
        return definitions.description(path);
    }
}
