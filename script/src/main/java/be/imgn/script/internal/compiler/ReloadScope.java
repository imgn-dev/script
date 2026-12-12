package be.imgn.script.internal.compiler;

import be.imgn.script.internal.java.JavaClasses;
import be.imgn.script.internal.vm.DefinitionRecord;
import be.imgn.script.internal.vm.EngineEvents;
import be.imgn.script.internal.vm.GlobalScope;
import be.imgn.script.internal.vm.ModuleInterface;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// The definitions a reload batch compiles against (milestone 7 design HR1): a snapshot without the interfaces of
/// the modules the batch replaces, nor the paths they publish, so that a replacement never compiles against the
/// version it replaces. Immutable.
final class ReloadScope implements GlobalScope {

    private final GlobalScope snapshot;

    /// The modules the batch replaces. Looked up only.
    private final Set<String> replaced;

    ReloadScope(GlobalScope snapshot, Set<String> replaced) {
        this.snapshot = snapshot;
        this.replaced = Set.copyOf(replaced);
    }

    @Override
    public @Nullable DefinitionRecord lookup(String path) {
        var record = snapshot.lookup(path);
        return record == null || isReplaced(record) ? null : record;
    }

    private boolean isReplaced(DefinitionRecord record) {
        var module = record.module();
        return module != null && replaced.contains(module);
    }

    @Override
    public boolean isNamespace(String path) {
        return snapshot.isNamespace(path);
    }

    @Override
    public List<DefinitionRecord> definitions() {
        var kept = new ArrayList<DefinitionRecord>();
        for (var record : snapshot.definitions()) {
            if (!isReplaced(record)) {
                kept.add(record);
            }
        }
        return kept;
    }

    @Override
    public @Nullable ModuleInterface moduleInterface(String moduleName) {
        return replaced.contains(moduleName) ? null : snapshot.moduleInterface(moduleName);
    }

    @Override
    public List<ModuleInterface> moduleInterfaces() {
        var kept = new ArrayList<ModuleInterface>();
        for (var moduleInterface : snapshot.moduleInterfaces()) {
            if (!replaced.contains(moduleInterface.moduleName())) {
                kept.add(moduleInterface);
            }
        }
        return kept;
    }

    @Override
    public @Nullable String replacementPermission(String path) {
        return snapshot.replacementPermission(path);
    }

    @Override
    public @Nullable String unorderedPublisher(String path) {
        return snapshot.unorderedPublisher(path);
    }

    @Override
    public @Nullable String otherPublisherInBatch(String path, String moduleName) {
        return snapshot.otherPublisherInBatch(path, moduleName);
    }

    @Override
    public JavaClasses javaClasses() {
        return snapshot.javaClasses();
    }

    @Override
    public EngineEvents events() {
        return snapshot.events();
    }
}
