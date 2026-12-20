package be.imgn.script.internal.compiler;

import be.imgn.script.internal.java.JavaClasses;
import be.imgn.script.internal.vm.DefinitionRecord;
import be.imgn.script.internal.vm.EngineEvents;
import be.imgn.script.internal.vm.GlobalScope;
import be.imgn.script.internal.vm.HostDescription;
import be.imgn.script.internal.vm.ModuleInterface;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// The definitions a source of a batch compiles against (milestone 6 design 6.4): those of the snapshot the
/// batch compiles against, the interfaces of the sources of the batch compiled before it, which it may import as
/// if they were installed, and the publications of those it is ordered after, its imports and theirs (design
/// 7.2). A path another source of the batch publishes is not in the scope of a source that is not ordered after
/// it, which would otherwise compile or fail depending on the order of the list: E0310 names the source to
/// import. Each source has its own scope, which never changes, so that its analysis is checked against it again.
final class BatchScope implements GlobalScope {

    private final GlobalScope snapshot;

    /// The interfaces of the sources of the batch compiled before this one, in the order they were compiled.
    private final Map<String, ModuleInterface> compiled;

    /// The modules of the batch that publish each path, in the order of the list, by path. Only looked up.
    private final Map<String, List<String>> publishers;

    /// The module of the source compiled in this scope.
    private final String current;

    /// The modules of the batch the source is ordered after.
    private final Set<String> visible;

    /// Returns the scope over `snapshot` of the source of `moduleName`, in a batch whose sources publish the paths
    /// `publishers` lists, after the sources whose interfaces are `compiled`, ordered after the modules of the
    /// batch `orderedAfter` names.
    BatchScope(
            GlobalScope snapshot,
            Map<String, List<String>> publishers,
            Map<String, ModuleInterface> compiled,
            String moduleName,
            Set<String> orderedAfter) {
        this.snapshot = snapshot;
        this.publishers = publishers;
        this.compiled = new LinkedHashMap<>(compiled);
        this.current = moduleName;
        this.visible = Set.copyOf(orderedAfter);
    }

    @Override
    public @Nullable DefinitionRecord lookup(String path) {
        var record = snapshot.lookup(path);
        var publisher = visiblePublisher(path);
        if (publisher == null) {
            return record;
        }
        if (record != null) {
            return record.ownedBy(publisher.moduleName());
        }
        var signature = publisher.publishedSignature(path);
        return DefinitionRecord.newPublication(path, signature, publisher.moduleName());
    }

    /// Returns the interface of the module of the batch the source being compiled is ordered after that
    /// publishes `path`, or `null` if none does.
    private @Nullable ModuleInterface visiblePublisher(String path) {
        for (var moduleName : publishers.getOrDefault(path, List.of())) {
            var moduleInterface = compiled.get(moduleName);
            if (visible.contains(moduleName) && moduleInterface != null && moduleInterface.publication(path) != null) {
                return moduleInterface;
            }
        }
        return null;
    }

    @Override
    public boolean isNamespace(String path) {
        return snapshot.isNamespace(path);
    }

    @Override
    public List<DefinitionRecord> definitions() {
        return snapshot.definitions();
    }

    @Override
    public @Nullable String replacementPermission(String path) {
        return snapshot.replacementPermission(path);
    }

    @Override
    public @Nullable String unorderedPublisher(String path) {
        return otherPublisherInBatch(path, current);
    }

    @Override
    public @Nullable String otherPublisherInBatch(String path, String moduleName) {
        for (var publisher : publishers.getOrDefault(path, List.of())) {
            if (!publisher.equals(moduleName) && !visible.contains(publisher)) {
                return publisher;
            }
        }
        return null;
    }

    @Override
    public @Nullable ModuleInterface moduleInterface(String moduleName) {
        var ofBatch = compiled.get(moduleName);
        return ofBatch != null ? ofBatch : snapshot.moduleInterface(moduleName);
    }

    @Override
    public List<ModuleInterface> moduleInterfaces() {
        var all = new ArrayList<>(snapshot.moduleInterfaces());
        all.addAll(compiled.values());
        return all;
    }

    @Override
    public JavaClasses javaClasses() {
        return snapshot.javaClasses();
    }

    @Override
    public EngineEvents events() {
        return snapshot.events();
    }

    @Override
    public boolean builtInRandom() {
        return snapshot.builtInRandom();
    }

    @Override
    public int ticksPerSecond() {
        return snapshot.ticksPerSecond();
    }

    @Override
    public @Nullable HostDescription description(String path) {
        return snapshot.description(path);
    }
}
