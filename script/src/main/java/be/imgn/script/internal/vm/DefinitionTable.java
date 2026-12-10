package be.imgn.script.internal.vm;

import be.imgn.script.internal.java.JavaClasses;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/// A VM's global definitions in definition order, with the namespaces they imply (design 7.1). Used on the VM's thread
/// only; [#snapshot()] gives an immutable view that any thread may read.
///
/// Snapshots are copy-on-write: a snapshot shares the table's maps, which the table copies before its next change, so
/// a snapshot takes constant time and the table copies at most once per snapshot. The maps a snapshot holds are never
/// changed again, which makes it safe to hand to another thread.
final class DefinitionTable implements GlobalScope {

    private final JavaClasses javaClasses;
    private Map<String, DefinitionRecord> definitions;

    /// For each namespace, the number of definitions under it; a namespace exists while that number is positive.
    private Map<String, Integer> namespaceSizes;

    /// Whether a snapshot shares the maps, which must then be copied before they change.
    private boolean shared;

    /// Creates an empty table, of an engine that declares no class.
    DefinitionTable() {
        this(JavaClasses.EMPTY);
    }

    /// Creates an empty table of an engine that declares `javaClasses`.
    DefinitionTable(JavaClasses javaClasses) {
        this.javaClasses = javaClasses;
        this.definitions = new LinkedHashMap<>();
        this.namespaceSizes = new HashMap<>();
    }

    /// Creates a table that starts with the definitions of `initial`: a VM's table starts with its
    /// engine's definitions (plan amendment 15), and has the snapshot's Java classes. It shares the
    /// snapshot's maps, which are never changed, and copies them before its first change, so creating it
    /// takes constant time and the records are never copied.
    DefinitionTable(Snapshot initial) {
        this.javaClasses = initial.javaClasses();
        this.definitions = initial.definitionsByPath();
        this.namespaceSizes = initial.namespaceSizes();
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
    public JavaClasses javaClasses() {
        return javaClasses;
    }

    /// Returns an immutable view of the current definitions.
    Snapshot snapshot() {
        shared = true;
        return new Snapshot(
                Collections.unmodifiableMap(definitions), Collections.unmodifiableMap(namespaceSizes), javaClasses);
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

    private void prepareChange() {
        if (shared) {
            definitions = new LinkedHashMap<>(definitions);
            namespaceSizes = new HashMap<>(namespaceSizes);
            shared = false;
        }
    }

    /// An immutable view of the table at the time it was taken, with the Java classes of its engine.
    record Snapshot(
            Map<String, DefinitionRecord> definitionsByPath,
            Map<String, Integer> namespaceSizes,
            JavaClasses javaClasses)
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

        /// Returns this snapshot with the Java classes `engineClasses`: the definitions of an engine, which its
        /// builder collected before the classes were computed.
        Snapshot withJavaClasses(JavaClasses engineClasses) {
            return new Snapshot(definitionsByPath, namespaceSizes, engineClasses);
        }
    }
}
