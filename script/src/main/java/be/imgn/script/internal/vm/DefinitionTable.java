package be.imgn.script.internal.vm;

import be.imgn.script.internal.java.JavaClasses;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/// A VM's global definitions in definition order, with the namespaces they imply (design 7.1), the interfaces
/// of the modules installed in it (milestone 6 design 6.4), and the module the host permitted to replace each
/// function it permitted a replacement of (milestone 6 design 7.3), which compiling a module reads from the
/// snapshot. Each definition's record names its owner: the engine, the host or a module (milestone 6 design 7.2).
/// Used on the VM's thread only; [#snapshot()] gives an immutable view that any thread may read.
///
/// Snapshots are copy-on-write: a snapshot shares the table's maps, which the table copies before its next
/// change, so a snapshot takes constant time and the table copies at most once per snapshot. The maps a
/// snapshot holds are never changed again, which makes it safe to hand to another thread.
final class DefinitionTable implements GlobalScope {

    private final JavaClasses javaClasses;

    /// The events of the engine the definitions belong to (milestone 6 design 9.1), in their own namespace.
    private final EngineEvents events;

    /// Whether the engine the definitions belong to has the built-in random generator.
    private final boolean builtInRandom;

    /// The tick rate of the engine the definitions belong to, 0 for an engine whose clock counts seconds.
    private final int ticksPerSecond;

    private Map<String, DefinitionRecord> definitions;

    /// For each namespace, the number of definitions under it; a namespace exists while that number is positive.
    private Map<String, Integer> namespaceSizes;

    /// The interface of each installed module, by name, in installation order (milestone 6 design 6.4).
    private Map<String, ModuleInterface> moduleInterfaces;

    /// The module the host permits to replace each function, by path (milestone 6 design 7.3), in the order
    /// the permissions were given.
    private Map<String, String> permissions;

    /// The host's description of each definition of the engine or the host that has one, by path, with the names of
    /// a host function's parameters: listed by `VmDefinitions`, never part of compilation. A reload never changes
    /// it, so [#save()] leaves it out.
    private Map<String, HostDescription> descriptions;

    /// Whether a snapshot shares the maps, which must then be copied before they change.
    private boolean shared;

    /// Creates an empty table, of an engine that declares no class.
    DefinitionTable() {
        this(JavaClasses.EMPTY);
    }

    /// Creates an empty table of an engine that declares `javaClasses`.
    DefinitionTable(JavaClasses javaClasses) {
        this.javaClasses = javaClasses;
        this.events = EngineEvents.NONE;
        this.builtInRandom = true;
        this.ticksPerSecond = 0;
        this.definitions = new LinkedHashMap<>();
        this.namespaceSizes = new HashMap<>();
        this.moduleInterfaces = new LinkedHashMap<>();
        this.permissions = new LinkedHashMap<>();
        this.descriptions = new HashMap<>();
    }

    /// Creates a table that starts with the definitions of `initial`: a VM's table starts with its
    /// engine's definitions (plan amendment 15), and has the snapshot's Java classes. It shares the
    /// snapshot's maps, which are never changed, and copies them before its first change, so creating it
    /// takes constant time and the records are never copied.
    DefinitionTable(Snapshot initial) {
        this.javaClasses = initial.javaClasses();
        this.events = initial.events();
        this.builtInRandom = initial.builtInRandom();
        this.ticksPerSecond = initial.ticksPerSecond();
        this.definitions = initial.definitionsByPath();
        this.namespaceSizes = initial.namespaceSizes();
        this.moduleInterfaces = initial.moduleInterfacesByName();
        this.permissions = initial.permissionsByPath();
        this.descriptions = initial.descriptionsByPath();
        this.shared = true;
    }

    @Override
    public @Nullable DefinitionRecord lookup(String path) {
        return definitions.get(path);
    }

    @Override
    public boolean isNamespace(String path) {
        return namespaceSizes.containsKey(path);
    }

    @Override
    public List<DefinitionRecord> definitions() {
        return List.copyOf(definitions.values());
    }

    @Override
    public @Nullable ModuleInterface moduleInterface(String moduleName) {
        return moduleInterfaces.get(moduleName);
    }

    @Override
    public List<ModuleInterface> moduleInterfaces() {
        return List.copyOf(moduleInterfaces.values());
    }

    @Override
    public @Nullable String replacementPermission(String path) {
        return permissions.get(path);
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
        return javaClasses;
    }

    @Override
    public EngineEvents events() {
        return events;
    }

    @Override
    public boolean builtInRandom() {
        return builtInRandom;
    }

    @Override
    public int ticksPerSecond() {
        return ticksPerSecond;
    }

    @Override
    public @Nullable HostDescription description(String path) {
        return descriptions.get(path);
    }

    /// Returns an immutable view of the current definitions.
    Snapshot snapshot() {
        shared = true;
        return new Snapshot(
                Collections.unmodifiableMap(definitions),
                Collections.unmodifiableMap(namespaceSizes),
                Collections.unmodifiableMap(moduleInterfaces),
                Collections.unmodifiableMap(permissions),
                Collections.unmodifiableMap(descriptions),
                javaClasses,
                events,
                builtInRandom,
                ticksPerSecond);
    }

    /// Sets the description of the definition at `path` to `description`, or removes it if it is `null` or tells
    /// nothing: a definition or a redefinition by the host states its description anew.
    void describe(String path, @Nullable HostDescription description) {
        var text = description == null || description.isEmpty() ? null : description;
        if (!Objects.equals(descriptions.get(path), text)) {
            prepareChange();
            if (text == null) {
                descriptions.remove(path);
            } else {
                descriptions.put(path, text);
            }
        }
    }

    /// Adds the definition of a path that is not defined, at the end of the definition order.
    ///
    /// @throws IllegalStateException if the path is a namespace, or one of its prefixes is defined (design 3.1)
    void add(DefinitionRecord record) {
        var path = record.path();
        requireDefinable(path);
        prepareChange();
        definitions.put(path, record);
        for (var prefix : GlobalPaths.namespacesOf(path)) {
            namespaceSizes.merge(prefix, 1, Integer::sum);
        }
    }

    /// Checks that `path` can be defined: it is not defined, not a namespace, and none of its prefixes is defined.
    ///
    /// @throws IllegalStateException if it cannot (design 3.1)
    void requireDefinable(String path) {
        if (definitions.containsKey(path)) {
            throw new IllegalStateException("'" + path + "' is already defined");
        }
        if (isNamespace(path)) {
            throw new IllegalStateException("cannot define '" + path + "': it is a namespace of other definitions");
        }
        for (var prefix : GlobalPaths.namespacesOf(path)) {
            if (definitions.containsKey(prefix)) {
                throw new IllegalStateException("cannot define '" + path + "': '" + prefix + "' is a definition, "
                        + "so it cannot be a namespace");
            }
        }
    }

    /// Adds the interface of a module just installed, at the end of the installation order.
    ///
    /// @throws IllegalStateException if a module of that name is installed
    void addModuleInterface(ModuleInterface moduleInterface) {
        var moduleName = moduleInterface.moduleName();
        if (moduleInterfaces.containsKey(moduleName)) {
            throw new IllegalStateException("a module named '" + moduleName + "' is already installed");
        }
        prepareChange();
        moduleInterfaces.put(moduleName, moduleInterface);
    }

    /// Replaces the interface of the installed module of its name with `moduleInterface`, its new version a reload
    /// installed (milestone 7 design 11.5 phase 3, amendment 93), keeping its place.
    void replaceModuleInterface(ModuleInterface moduleInterface) {
        var moduleName = moduleInterface.moduleName();
        if (!moduleInterfaces.containsKey(moduleName)) {
            throw new IllegalStateException("no module named '" + moduleName + "' is installed");
        }
        prepareChange();
        moduleInterfaces.put(moduleName, moduleInterface);
    }

    /// Replaces the definition of `record`'s path with `record`, keeping its place in the definition order: the
    /// same definition with another owner (milestone 6 design 7.3).
    void replace(DefinitionRecord record) {
        if (!definitions.containsKey(record.path())) {
            throw new IllegalStateException("'" + record.path() + "' is not defined");
        }
        prepareChange();
        definitions.put(record.path(), record);
    }

    /// Permits the module `moduleName` to replace the function at `path`, in place of any module permitted
    /// before (milestone 6 design 7.3).
    void permit(String path, String moduleName) {
        prepareChange();
        permissions.put(path, moduleName);
    }

    /// Withdraws the permission to replace the function at `path`, which its permitted module has used.
    void withdrawPermission(String path) {
        if (permissions.containsKey(path)) {
            prepareChange();
            permissions.remove(path);
        }
    }

    /// Removes the definition of `path`, and the namespaces that only it implied.
    void remove(String path) {
        if (!definitions.containsKey(path)) {
            throw new IllegalStateException("'" + path + "' is not defined");
        }
        prepareChange();
        definitions.remove(path);
        for (var prefix : GlobalPaths.namespacesOf(path)) {
            namespaceSizes.computeIfPresent(prefix, (_, size) -> size == 1 ? null : size - 1);
        }
    }

    /// Returns the table's maps as they are, which the table copies before its next change, so that
    /// [#reinstate(Saved)] can put them back: what a reload's journal records (milestone 7 design 11.5). Takes
    /// constant time, as a snapshot does.
    Saved save() {
        shared = true;
        return new Saved(definitions, namespaceSizes, moduleInterfaces, permissions);
    }

    /// Puts back the maps `saved` holds, which no change touched since [#save()] returned them.
    void reinstate(Saved saved) {
        definitions = saved.definitions();
        namespaceSizes = saved.namespaceSizes();
        moduleInterfaces = saved.moduleInterfaces();
        permissions = saved.permissions();
        shared = true;
    }

    private void prepareChange() {
        if (shared) {
            definitions = new LinkedHashMap<>(definitions);
            namespaceSizes = new HashMap<>(namespaceSizes);
            moduleInterfaces = new LinkedHashMap<>(moduleInterfaces);
            permissions = new LinkedHashMap<>(permissions);
            descriptions = new HashMap<>(descriptions);
            shared = false;
        }
    }

    /// The maps of a table at the time [#save()] took them, never changed again.
    ///
    /// @param definitions the definitions, by path, in definition order
    /// @param namespaceSizes the number of definitions under each namespace
    /// @param moduleInterfaces the interfaces of the installed modules, by name, in installation order
    /// @param permissions the module permitted to replace each function, by path
    record Saved(
            Map<String, DefinitionRecord> definitions,
            Map<String, Integer> namespaceSizes,
            Map<String, ModuleInterface> moduleInterfaces,
            Map<String, String> permissions) {}

    /// An immutable view of the table at the time it was taken: its definitions, namespaces and module
    /// interfaces, with the Java classes, the events, the built-in generator and the tick rate of its engine.
    record Snapshot(
            Map<String, DefinitionRecord> definitionsByPath,
            Map<String, Integer> namespaceSizes,
            Map<String, ModuleInterface> moduleInterfacesByName,
            Map<String, String> permissionsByPath,
            Map<String, HostDescription> descriptionsByPath,
            JavaClasses javaClasses,
            EngineEvents events,
            boolean builtInRandom,
            int ticksPerSecond)
            implements GlobalScope {

        @Override
        public @Nullable DefinitionRecord lookup(String path) {
            return definitionsByPath.get(path);
        }

        @Override
        public boolean isNamespace(String path) {
            return namespaceSizes.containsKey(path);
        }

        @Override
        public List<DefinitionRecord> definitions() {
            return List.copyOf(definitionsByPath.values());
        }

        @Override
        public @Nullable ModuleInterface moduleInterface(String moduleName) {
            return moduleInterfacesByName.get(moduleName);
        }

        @Override
        public List<ModuleInterface> moduleInterfaces() {
            return List.copyOf(moduleInterfacesByName.values());
        }

        @Override
        public @Nullable String replacementPermission(String path) {
            return permissionsByPath.get(path);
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
        public @Nullable HostDescription description(String path) {
            return descriptionsByPath.get(path);
        }

        /// Returns this snapshot with the Java classes `engineClasses`: the definitions of an engine, which its
        /// builder collected before the classes were computed.
        Snapshot withJavaClasses(JavaClasses engineClasses) {
            return new Snapshot(
                    definitionsByPath,
                    namespaceSizes,
                    moduleInterfacesByName,
                    permissionsByPath,
                    descriptionsByPath,
                    engineClasses,
                    events,
                    builtInRandom,
                    ticksPerSecond);
        }

        /// Returns this snapshot with the events `engineEvents`: the definitions of an engine, which its
        /// builder collected before the signatures of its events were computed.
        Snapshot withEvents(EngineEvents engineEvents) {
            return new Snapshot(
                    definitionsByPath,
                    namespaceSizes,
                    moduleInterfacesByName,
                    permissionsByPath,
                    descriptionsByPath,
                    javaClasses,
                    engineEvents,
                    builtInRandom,
                    ticksPerSecond);
        }

        /// Returns this snapshot of an engine with the built-in random generator if `engineRandom`, whose clock
        /// counts `engineTicksPerSecond` ticks per second, 0 for seconds: the definitions of an engine, whose
        /// builder learns the settings when the engine is built.
        Snapshot withSettings(boolean engineRandom, int engineTicksPerSecond) {
            return new Snapshot(
                    definitionsByPath,
                    namespaceSizes,
                    moduleInterfacesByName,
                    permissionsByPath,
                    descriptionsByPath,
                    javaClasses,
                    events,
                    engineRandom,
                    engineTicksPerSecond);
        }
    }
}
