package be.imgn.script.internal.vm;

import be.imgn.script.internal.java.JavaClasses;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;

/// The definitions one module sees under the engine's declaration rules (design 5.8): those of `definitions`
/// without the paths `hidden` accepts, which are to the module paths nothing defines, and without the namespaces
/// only such paths make. A publication still conflicts with a hidden path ([#unrestricted()]). Immutable over an
/// immutable scope.
public final class RestrictedScope implements GlobalScope {

    private final GlobalScope definitions;

    /// Whether the rules hide a path from the module.
    private final Predicate<String> hidden;

    /// The namespaces of the paths the module sees. Only looked up.
    private final Set<String> namespaces;

    /// Creates the scope of `definitions` without the paths `hidden` accepts.
    public RestrictedScope(GlobalScope definitions, Predicate<String> hidden) {
        this.definitions = definitions;
        this.hidden = hidden;
        this.namespaces = namespacesOf(definitions, hidden);
    }

    private static Set<String> namespacesOf(GlobalScope definitions, Predicate<String> hidden) {
        var namespaces = new HashSet<String>();
        for (var record : definitions.definitions()) {
            if (!hidden.test(record.path())) {
                namespaces.addAll(GlobalPaths.namespacesOf(record.path()));
            }
        }
        return namespaces;
    }

    @Override
    public @Nullable DefinitionRecord lookup(String path) {
        return hidden.test(path) ? null : definitions.lookup(path);
    }

    @Override
    public boolean isNamespace(String path) {
        return namespaces.contains(path) && definitions.isNamespace(path);
    }

    @Override
    public List<DefinitionRecord> definitions() {
        return definitions.definitions().stream()
                .filter(record -> !hidden.test(record.path()))
                .toList();
    }

    /// Returns the definitions without the rules: what a publication of the module conflicts with.
    public GlobalScope unrestricted() {
        return definitions;
    }

    @Override
    public @Nullable ModuleInterface moduleInterface(String moduleName) {
        return definitions.moduleInterface(moduleName);
    }

    @Override
    public List<ModuleInterface> moduleInterfaces() {
        return definitions.moduleInterfaces();
    }

    @Override
    public @Nullable String replacementPermission(String path) {
        return definitions.replacementPermission(path);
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
