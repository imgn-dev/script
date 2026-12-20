package be.imgn.script.internal.vm;

import be.imgn.script.internal.java.JavaClasses;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/// A VM's definitions as they would be once some modules of a list are installed, for checking the modules after
/// them before any is (milestone 7 design 10.1 phase 1): the VM's own, the interfaces of those modules, and their
/// publications, a replaced function owned by its replacer. Changes nothing in the VM. Used on the VM's thread,
/// for one check.
final class BatchOverlay implements GlobalScope {

    private final GlobalScope definitions;

    /// The interfaces of the modules counted as installed, by name, in list order.
    private final Map<String, ModuleInterface> added = new LinkedHashMap<>();

    BatchOverlay(GlobalScope definitions) {
        this.definitions = definitions;
    }

    /// Counts the module whose interface is `moduleInterface` as installed, its publications made.
    void add(ModuleInterface moduleInterface) {
        added.put(moduleInterface.moduleName(), moduleInterface);
    }

    /// Returns the name of the module counted as installed that publishes or replaces `path`, or `null`.
    @Nullable
    String publisherOf(String path) {
        var publisher = publishingInterface(path);
        return publisher == null ? null : publisher.moduleName();
    }

    private @Nullable ModuleInterface publishingInterface(String path) {
        for (var moduleInterface : added.values()) {
            if (moduleInterface.publication(path) != null) {
                return moduleInterface;
            }
        }
        return null;
    }

    @Override
    public @Nullable DefinitionRecord lookup(String path) {
        var record = definitions.lookup(path);
        var publisher = publishingInterface(path);
        if (publisher == null) {
            return record;
        }
        if (record != null) {
            return record.ownedBy(publisher.moduleName());
        }
        return DefinitionRecord.newPublication(path, publisher.publishedSignature(path), publisher.moduleName());
    }

    @Override
    public boolean isNamespace(String path) {
        return definitions.isNamespace(path);
    }

    @Override
    public List<DefinitionRecord> definitions() {
        return definitions.definitions();
    }

    @Override
    public @Nullable ModuleInterface moduleInterface(String moduleName) {
        var ofList = added.get(moduleName);
        return ofList != null ? ofList : definitions.moduleInterface(moduleName);
    }

    @Override
    public List<ModuleInterface> moduleInterfaces() {
        var all = new ArrayList<>(definitions.moduleInterfaces());
        all.addAll(added.values());
        return all;
    }

    @Override
    public @Nullable String replacementPermission(String path) {
        return definitions.replacementPermission(path);
    }

    @Override
    public @Nullable String unorderedPublisher(String path) {
        return null;
    }

    @Override
    public @Nullable String otherPublisherInBatch(String path, String moduleName) {
        return null;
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
